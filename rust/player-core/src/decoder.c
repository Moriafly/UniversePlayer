#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <poll.h>
#include <stdint.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>
#include <libavutil/replaygain.h>
#include <libswresample/swresample.h>

typedef struct {
    int pcm_sample_rate_hz;
    int dsd_bit_rate;
    int channels;
    int packed_integer_bits;
    int source_integer_bits;
} AudioFormat;

typedef struct {
    AVFormatContext *input;
    AVIOContext *io;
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
    int fd;
    int cancel_fd;
    int saved_fd_flags;
    int64_t trim_timestamp;
    int64_t trim_samples;
} Decoder;

static int cancelled(void *opaque)
{
    const Decoder *decoder = opaque;
    struct pollfd wake = { .fd = decoder->cancel_fd, .events = POLLIN };
    return poll(&wake, 1, 0) > 0 && wake.revents != 0;
}

static int read_input(void *opaque, uint8_t *data, int capacity)
{
    const Decoder *decoder = opaque;
    struct pollfd descriptors[] = {
        { .fd = decoder->fd, .events = POLLIN },
        { .fd = decoder->cancel_fd, .events = POLLIN },
    };

    for (;;) {
        if (poll(descriptors, 2, -1) < 0) {
            if (errno == EINTR)
                continue;
            return AVERROR(errno);
        }
        if (descriptors[1].revents)
            return AVERROR_EXIT;

        const ssize_t count = read(decoder->fd, data, capacity);
        if (count >= 0)
            return count ? (int)count : AVERROR_EOF;
        if (errno != EINTR && errno != EAGAIN)
            return AVERROR(errno);
    }
}

static int64_t seek_input(void *opaque, int64_t offset, int whence)
{
    const Decoder *decoder = opaque;
    if (cancelled(opaque))
        return AVERROR_EXIT;
    if (whence & AVSEEK_SIZE) {
        struct stat stat;
        return fstat(decoder->fd, &stat) == 0 ? stat.st_size : AVERROR(errno);
    }
    const off_t position = lseek(decoder->fd, offset, whence & ~AVSEEK_FORCE);
    return position < 0 ? AVERROR(errno) : position;
}

static int open_input(Decoder *decoder)
{
    const int buffer_size = 32 * 1024;
    struct stat stat;
    if (fstat(decoder->fd, &stat) < 0)
        return AVERROR(errno);
    if (S_ISFIFO(stat.st_mode) || S_ISSOCK(stat.st_mode)) {
        const int flags = fcntl(decoder->fd, F_GETFL);
        if (flags < 0)
            return AVERROR(errno);
        if (!(flags & O_NONBLOCK)) {
            if (fcntl(decoder->fd, F_SETFL, flags | O_NONBLOCK) < 0)
                return AVERROR(errno);
            decoder->saved_fd_flags = flags;
        }
    }

    uint8_t *buffer = av_malloc(buffer_size);
    if (!buffer)
        return AVERROR(ENOMEM);
    const int seekable = S_ISREG(stat.st_mode) || S_ISBLK(stat.st_mode);
    decoder->io = avio_alloc_context(buffer, buffer_size, 0, decoder, read_input, NULL,
                                     seekable ? seek_input : NULL);
    if (!decoder->io) {
        av_free(buffer);
        return AVERROR(ENOMEM);
    }
    decoder->input = avformat_alloc_context();
    if (!decoder->input)
        return AVERROR(ENOMEM);
    decoder->input->pb = decoder->io;
    decoder->input->flags |= AVFMT_FLAG_CUSTOM_IO;
    decoder->input->interrupt_callback = (AVIOInterruptCB){ cancelled, decoder };
    return avformat_open_input(&decoder->input, NULL, NULL, NULL);
}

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
    if (decoder->io) {
        av_freep(&decoder->io->buffer);
        avio_context_free(&decoder->io);
    }
    if (decoder->saved_fd_flags >= 0)
        fcntl(decoder->fd, F_SETFL, decoder->saved_fd_flags);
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
        if (cancelled(decoder))
            return AVERROR_EXIT;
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

int up_decoder_integer_bits(const Decoder *decoder);

static int configure_output(Decoder *decoder, int dsd, int raw_dsd, int try_integer_pcm,
                            int output_rate, int output_channels)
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
        .pcm_sample_rate_hz = dsd && raw_dsd ? 0 : rate,
        .dsd_bit_rate = dsd ? rate * 8 : 0,
        .channels = channels,
    };
    if (dsd && raw_dsd)
        return 0;

    if (try_integer_pcm && !dsd && !output_rate && !output_channels && channels <= 2) {
        const int bits = up_decoder_integer_bits(decoder);
        const int storage = av_get_bytes_per_sample(frame->format) * 8;
        if (bits > 0 && bits <= 32 && storage >= bits && storage <= 32) {
            decoder->output.source_integer_bits = bits;
            decoder->output.packed_integer_bits = bits <= 16 ? 16 : bits <= 24 ? 24 : 32;
            return 0;
        }
    }

    const int preserve_pcm = output_channels < 0 && !dsd;
    // Preserve the source rate where AudioTrack supports it. DSD's FFmpeg
    // rate counts bytes per channel, so halve it to keep the 44.1/48 kHz family.
    while (!preserve_pcm && decoder->output.pcm_sample_rate_hz > 192000)
        decoder->output.pcm_sample_rate_hz /= 2;
    if (!preserve_pcm && channels > 2)
        decoder->output.channels = 2;
    if (output_rate > 0)
        decoder->output.pcm_sample_rate_hz = output_rate;
    if (output_channels > 0)
        decoder->output.channels = output_channels;
    AVChannelLayout output_layout = {0};
    AVChannelLayout input_layout;
    av_channel_layout_default(&input_layout, channels);
    const AVChannelLayout *layout = frame->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC
        ? &input_layout : &frame->ch_layout;
    if (preserve_pcm) {
        status = av_channel_layout_copy(&output_layout, layout);
    } else {
        av_channel_layout_default(&output_layout, decoder->output.channels);
    }
    if (status >= 0) {
        status = swr_alloc_set_opts2(&decoder->resampler,
                                    &output_layout, AV_SAMPLE_FMT_FLT, decoder->output.pcm_sample_rate_hz,
                                    layout, frame->format, rate, 0, NULL);
    }
    av_channel_layout_uninit(&output_layout);
    av_channel_layout_uninit(&input_layout);
    return status < 0 ? status : swr_init(decoder->resampler);
}

int up_decoder_channel_position(const Decoder *decoder, unsigned int index)
{
    if (decoder->input_layout.order != AV_CHANNEL_ORDER_UNSPEC)
        return av_channel_layout_channel_from_index(&decoder->input_layout, index);
    AVChannelLayout layout;
    av_channel_layout_default(&layout, decoder->input_layout.nb_channels);
    const int position = av_channel_layout_channel_from_index(&layout, index);
    av_channel_layout_uninit(&layout);
    return position;
}

int up_decoder_integer_bits(const Decoder *decoder)
{
    switch (av_get_packed_sample_fmt(decoder->input_format)) {
        case AV_SAMPLE_FMT_U8:
        case AV_SAMPLE_FMT_S16:
        case AV_SAMPLE_FMT_S32:
        case AV_SAMPLE_FMT_S64:
            return decoder->codec->bits_per_raw_sample > 0 ? decoder->codec->bits_per_raw_sample
                : av_get_exact_bits_per_sample(decoder->codec->codec_id);
        default:
            return 0;
    }
}

static int receive_audio(Decoder *decoder)
{
    AVFrame *frame = decoder->frame;
    AVStream *stream = decoder->input->streams[decoder->stream_index];
    for (;;) {
        const int status = receive_frame(decoder);
        if (status < 0)
            return status;
        int64_t skip = decoder->trim_samples;
        if (decoder->trim_timestamp != AV_NOPTS_VALUE &&
            frame->best_effort_timestamp != AV_NOPTS_VALUE) {
            skip = av_rescale_q(decoder->trim_timestamp - frame->best_effort_timestamp,
                               stream->time_base, (AVRational){ 1, frame->sample_rate });
        }
        if (skip < frame->nb_samples) {
            decoder->frame_offset = skip > 0 ? (int)skip : 0;
            decoder->trim_timestamp = AV_NOPTS_VALUE;
            decoder->trim_samples = 0;
            return 0;
        }
        if (decoder->trim_timestamp == AV_NOPTS_VALUE)
            decoder->trim_samples -= frame->nb_samples;
        av_frame_unref(frame);
    }
}

int up_decoder_open(int fd, int cancel_fd, int raw_dsd, int try_integer_pcm, int64_t start_ms,
                    int output_rate, int output_channels,
                    Decoder **result, AudioFormat *format, int64_t *duration_ms)
{
    Decoder *decoder = av_mallocz(sizeof(*decoder));
    if (!decoder)
        return AVERROR(ENOMEM);
    decoder->fd = fd;
    decoder->cancel_fd = cancel_fd;
    decoder->saved_fd_flags = -1;
    decoder->trim_timestamp = AV_NOPTS_VALUE;
    int status = open_input(decoder);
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
    *duration_ms = stream->duration > 0
        ? av_rescale_q(stream->duration, stream->time_base, (AVRational){ 1, 1000 })
        : decoder->input->duration > 0 ? decoder->input->duration / 1000 : 0;
    if (start_ms > 0) {
        const int64_t stream_start = stream->start_time == AV_NOPTS_VALUE ? 0 : stream->start_time;
        const int64_t target = stream_start +
            av_rescale_q(start_ms, (AVRational){ 1, 1000 }, stream->time_base);
        // Include preroll for formats whose decoded samples depend on earlier packets.
        const int64_t seek_ms = start_ms > 250 ? start_ms - 250 : 0;
        const int64_t seek = stream_start +
            av_rescale_q(seek_ms, (AVRational){ 1, 1000 }, stream->time_base);
        if (seek_ms && (decoder->io->seekable & AVIO_SEEKABLE_NORMAL)) {
            status = av_seek_frame(decoder->input, decoder->stream_index, seek, AVSEEK_FLAG_BACKWARD);
            if (status < 0) {
                status = av_seek_frame(decoder->input, decoder->stream_index, stream_start, AVSEEK_FLAG_BACKWARD);
                if (status < 0)
                    goto fail;
                decoder->trim_samples = av_rescale(start_ms, stream->codecpar->sample_rate, 1000);
            } else {
                decoder->trim_timestamp = target;
                decoder->trim_samples = av_rescale(start_ms - seek_ms, stream->codecpar->sample_rate, 1000);
            }
        } else {
            decoder->trim_samples = av_rescale(start_ms, stream->codecpar->sample_rate, 1000);
        }
    }
    status = receive_audio(decoder);
    if (status < 0)
        goto fail;
    status = configure_output(decoder, dsd, raw_dsd, try_integer_pcm, output_rate, output_channels);
    if (status < 0)
        goto fail;
    *format = decoder->output;
    *result = decoder;
    return 0;

fail:
    up_decoder_close(decoder);
    return status;
}

static int pack_integer_frame(Decoder *decoder, uint8_t *output, int capacity)
{
    AVFrame *frame = decoder->frame;
    const int channels = decoder->output.channels;
    const int planar = av_sample_fmt_is_planar(frame->format);
    const int input_bytes = av_get_bytes_per_sample(frame->format);
    const int output_bytes = decoder->output.packed_integer_bits / 8;
    const int available = frame->nb_samples - decoder->frame_offset;
    const int frames = available < capacity ? available : capacity;
    for (int i = 0; i < frames; i++) {
        const int position = decoder->frame_offset + i;
        for (int channel = 0; channel < channels; channel++) {
            const uint8_t *input = planar
                ? frame->extended_data[channel] + (size_t)position * input_bytes
                : frame->data[0] + ((size_t)position * channels + channel) * input_bytes;
            uint32_t sample;
            if (input_bytes == 1) {
                // FFmpeg exposes eight-bit PCM as unsigned even for a signed file.
                sample = (uint32_t)((int)*input - 128) << 24;
            } else if (input_bytes == 2) {
                uint16_t value;
                memcpy(&value, input, sizeof(value));
                sample = (uint32_t)value << 16;
            } else {
                memcpy(&sample, input, sizeof(sample));
            }
            // FFmpeg left-aligns the valid bits in its native integer container.
            const int discarded = 32 - output_bytes * 8;
            if (discarded && (sample & ((UINT32_C(1) << discarded) - 1)))
                return AVERROR_INVALIDDATA;
            sample >>= discarded;
            for (int j = 0; j < output_bytes; j++) {
                *output++ = (uint8_t)(sample >> (j * 8));
            }
        }
    }
    decoder->frame_offset += frames;
    if (decoder->frame_offset == frame->nb_samples) {
        av_frame_unref(frame);
        decoder->frame_offset = 0;
    }
    return frames * channels * output_bytes;
}

int up_decoder_read(Decoder *decoder, uint8_t *data, int capacity)
{
    if (cancelled(decoder))
        return AVERROR_EXIT;
    AVFrame *frame = decoder->frame;
    const int integer_bytes = decoder->output.packed_integer_bits / 8;
    const int raw_dsd = !decoder->resampler && !integer_bytes;
    const int frame_bytes = decoder->output.channels
        * (raw_dsd ? 1 : integer_bytes ? integer_bytes : (int)sizeof(float));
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
            const int status = receive_audio(decoder);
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

        if (integer_bytes) {
            return pack_integer_frame(decoder, data, output_capacity);
        }
        if (raw_dsd) {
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

        const int planar = av_sample_fmt_is_planar(frame->format);
        const int planes = planar ? frame->ch_layout.nb_channels : 1;
        const uint8_t *input[planes];
        const int stride = av_get_bytes_per_sample(frame->format) *
            (planar ? 1 : frame->ch_layout.nb_channels);
        for (int plane = 0; plane < planes; plane++)
            input[plane] = frame->extended_data[plane] + (size_t)decoder->frame_offset * stride;
        const int samples = swr_convert(decoder->resampler, &data, output_capacity,
                                        input, frame->nb_samples - decoder->frame_offset);
        decoder->frame_offset = 0;
        av_frame_unref(frame);
        if (samples)
            return samples < 0 ? samples : samples * frame_bytes;
    }
}

const char *up_decoder_tag(Decoder *decoder, const char *key)
{
    AVStream *stream = decoder->input->streams[decoder->stream_index];
    const AVDictionaryEntry *entry = av_dict_get(stream->metadata, key, NULL, 0);
    if (!entry)
        entry = av_dict_get(decoder->input->metadata, key, NULL, 0);
    return entry ? entry->value : NULL;
}

void up_decoder_replay_gain(Decoder *decoder, double *levels)
{
    AVCodecParameters *parameters = decoder->input->streams[decoder->stream_index]->codecpar;
    const AVPacketSideData *side = av_packet_side_data_get(parameters->coded_side_data,
        parameters->nb_coded_side_data, AV_PKT_DATA_REPLAYGAIN);
    if (!side || side->size < sizeof(AVReplayGain))
        return;
    AVReplayGain gain;
    memcpy(&gain, side->data, sizeof(gain));
    levels[0] = gain.track_gain != INT32_MIN ? gain.track_gain / 100000.0 : NAN;
    levels[1] = gain.track_peak / 100000.0;
    levels[2] = gain.album_gain != INT32_MIN ? gain.album_gain / 100000.0 : NAN;
    levels[3] = gain.album_peak / 100000.0;
}
