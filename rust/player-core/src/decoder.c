#include <errno.h>
#include <stdint.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/dict.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>
#include <libswresample/swresample.h>

typedef struct {
    int source_dsd_bit_rate;
    int sample_rate;
    int channels;
    int raw_dsd;
} AudioFormat;

typedef struct {
    AVFormatContext *input;
    AVCodecContext *codec;
    AVPacket *packet;
    AVFrame *frame;
    SwrContext *resampler;
    AVChannelLayout input_layout;
    AudioFormat output;
    int stream_index;
    int input_rate;
    int input_format;
    int frame_offset;
    int input_eof;
} Decoder;

void up_decoder_close(Decoder *decoder)
{
    if (!decoder)
        return;
    swr_free(&decoder->resampler);
    av_channel_layout_uninit(&decoder->input_layout);
    av_frame_free(&decoder->frame);
    av_packet_free(&decoder->packet);
    avcodec_free_context(&decoder->codec);
    avformat_close_input(&decoder->input);
    av_free(decoder);
}

static int is_dsd(enum AVCodecID codec)
{
    switch (codec) {
    case AV_CODEC_ID_DSD_LSBF:
    case AV_CODEC_ID_DSD_LSBF_PLANAR:
    case AV_CODEC_ID_DSD_MSBF:
    case AV_CODEC_ID_DSD_MSBF_PLANAR:
    case AV_CODEC_ID_DST:
        return 1;
    default:
        return 0;
    }
}

static int receive_frame(Decoder *decoder)
{
    for (;;) {
        int status = avcodec_receive_frame(decoder->codec, decoder->frame);
        if (status != AVERROR(EAGAIN))
            return status;
        if (decoder->input_eof)
            return AVERROR_BUG;

        do {
            av_packet_unref(decoder->packet);
            status = av_read_frame(decoder->input, decoder->packet);
        } while (status >= 0 && decoder->packet->stream_index != decoder->stream_index);

        if (status == AVERROR_EOF) {
            decoder->input_eof = 1;
            status = avcodec_send_packet(decoder->codec, NULL);
        } else if (status >= 0) {
            status = avcodec_send_packet(decoder->codec, decoder->packet);
            av_packet_unref(decoder->packet);
        }
        if (status < 0)
            return status;
    }
}

static int configure_output(Decoder *decoder, int dsd, int raw_dsd)
{
    const AVFrame *frame = decoder->frame;
    const int channels = frame->ch_layout.nb_channels;
    const int rate = frame->sample_rate;
    if (channels <= 0 || rate <= 0 || (dsd && rate > INT32_MAX / 8))
        return AVERROR_INVALIDDATA;
    if (dsd && frame->format != AV_SAMPLE_FMT_DSD)
        return AVERROR_INVALIDDATA;
    int status = av_channel_layout_copy(&decoder->input_layout, &frame->ch_layout);
    if (status < 0)
        return status;
    decoder->input_rate = rate;
    decoder->input_format = frame->format;
    decoder->output = (AudioFormat){
        .source_dsd_bit_rate = dsd ? rate * 8 : 0,
        .sample_rate = rate,
        .channels = channels,
        .raw_dsd = dsd && raw_dsd,
    };
    if (decoder->output.raw_dsd)
        return 0;

    // Preserve the source rate where AudioTrack supports it. DSD's FFmpeg
    // rate counts bytes per channel, so halve it to keep the 44.1/48 kHz family.
    while (decoder->output.sample_rate > 192000)
        decoder->output.sample_rate /= 2;
    if (channels > 2)
        decoder->output.channels = 2;
    AVChannelLayout output_layout;
    AVChannelLayout input_layout;
    av_channel_layout_default(&output_layout, decoder->output.channels);
    av_channel_layout_default(&input_layout, channels);
    const AVChannelLayout *layout = frame->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC
        ? &input_layout : &frame->ch_layout;
    status = swr_alloc_set_opts2(&decoder->resampler,
                                &output_layout, AV_SAMPLE_FMT_FLT, decoder->output.sample_rate,
                                layout, frame->format, rate, 0, NULL);
    av_channel_layout_uninit(&output_layout);
    av_channel_layout_uninit(&input_layout);
    return status < 0 ? status : swr_init(decoder->resampler);
}

int up_decoder_open(int fd, int raw_dsd, Decoder **result, AudioFormat *format)
{
    Decoder *decoder = av_mallocz(sizeof(*decoder));
    if (!decoder)
        return AVERROR(ENOMEM);
    AVDictionary *options = NULL;
    int status = av_dict_set_int(&options, "fd", fd, 0);
    if (status >= 0)
        status = avformat_open_input(&decoder->input, "fd:", NULL, &options);
    av_dict_free(&options);
    if (status < 0)
        goto fail;
    status = avformat_find_stream_info(decoder->input, NULL);
    if (status < 0)
        goto fail;

    const AVCodec *codec = NULL;
    status = av_find_best_stream(decoder->input, AVMEDIA_TYPE_AUDIO, -1, -1, &codec, 0);
    if (status < 0)
        goto fail;
    decoder->stream_index = status;
    decoder->codec = avcodec_alloc_context3(codec);
    decoder->packet = av_packet_alloc();
    decoder->frame = av_frame_alloc();
    if (!decoder->codec || !decoder->packet || !decoder->frame) {
        status = AVERROR(ENOMEM);
        goto fail;
    }
    AVStream *stream = decoder->input->streams[decoder->stream_index];
    status = avcodec_parameters_to_context(decoder->codec, stream->codecpar);
    if (status < 0)
        goto fail;
    decoder->codec->pkt_timebase = stream->time_base;
    const int dsd = is_dsd(codec->id);
    if (dsd)
        decoder->codec->request_sample_fmt = AV_SAMPLE_FMT_DSD;
    status = avcodec_open2(decoder->codec, codec, NULL);
    if (status < 0)
        goto fail;
    status = receive_frame(decoder);
    if (status < 0)
        goto fail;
    status = configure_output(decoder, dsd, raw_dsd);
    if (status < 0)
        goto fail;
    *format = decoder->output;
    *result = decoder;
    return 0;

fail:
    up_decoder_close(decoder);
    return status;
}

int up_decoder_read(Decoder *decoder, uint8_t *data, int capacity)
{
    AVFrame *frame = decoder->frame;
    const int frame_bytes = decoder->output.channels
        * (decoder->output.raw_dsd ? 1 : (int)sizeof(float));
    const int output_capacity = capacity / frame_bytes;
    if (output_capacity == 0)
        return AVERROR(EINVAL);

    if (decoder->resampler) {
        // Pull already buffered PCM without signaling end of input.
        const uint8_t *empty = NULL;
        const int samples = swr_convert(decoder->resampler, &data, output_capacity, &empty, 0);
        if (samples)
            return samples < 0 ? samples : samples * frame_bytes;
    }

    for (;;) {
        if (!frame->nb_samples) {
            const int status = receive_frame(decoder);
            if (status == AVERROR_EOF) {
                if (!decoder->resampler)
                    return 0;
                const int samples = swr_convert(decoder->resampler, &data, output_capacity, NULL, 0);
                return samples < 0 ? samples : samples * frame_bytes;
            }
            if (status < 0)
                return status;
            if (frame->sample_rate != decoder->input_rate || frame->format != decoder->input_format
                || av_channel_layout_compare(&frame->ch_layout, &decoder->input_layout) != 0)
                return AVERROR_INPUT_CHANGED;
        }

        if (decoder->output.raw_dsd) {
            // AV_SAMPLE_FMT_DSD is packed, chronological and MSB first.
            int samples = frame->nb_samples - decoder->frame_offset;
            if (samples > output_capacity)
                samples = output_capacity;
            const int bytes = samples * frame_bytes;
            memcpy(data, frame->data[0] + (size_t)decoder->frame_offset * frame_bytes, bytes);
            decoder->frame_offset += samples;
            if (decoder->frame_offset == frame->nb_samples) {
                av_frame_unref(frame);
                decoder->frame_offset = 0;
            }
            return bytes;
        }

        const int samples = swr_convert(decoder->resampler, &data, output_capacity,
                                        (const uint8_t * const *)frame->extended_data, frame->nb_samples);
        av_frame_unref(frame);
        if (samples)
            return samples < 0 ? samples : samples * frame_bytes;
    }
}
