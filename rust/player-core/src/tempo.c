#include <errno.h>
#include <math.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include <libavfilter/avfilter.h>
#include <libavfilter/buffersink.h>
#include <libavfilter/buffersrc.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/frame.h>
#include <libavutil/mem.h>
#include <libavutil/opt.h>
#include <libavutil/samplefmt.h>

static int add_source(AVFilterGraph *graph, AVFilterContext **source, int rate, int channels)
{
    *source = avfilter_graph_alloc_filter(graph, avfilter_get_by_name("abuffer"), "pcm_in");
    if (!*source)
        return AVERROR(ENOMEM);
    AVBufferSrcParameters *parameters = av_buffersrc_parameters_alloc();
    if (!parameters)
        return AVERROR(ENOMEM);
    parameters->format = AV_SAMPLE_FMT_FLT;
    parameters->sample_rate = rate;
    parameters->time_base = (AVRational){ 1, rate };
    av_channel_layout_default(&parameters->ch_layout, channels);
    int status = av_buffersrc_parameters_set(*source, parameters);
    av_channel_layout_uninit(&parameters->ch_layout);
    av_free(parameters);
    return status < 0 ? status : avfilter_init_dict(*source, NULL);
}

static int collect(AVFilterContext *sink, AVFrame *frame, float *output,
                   int output_frames, int channels, int *written)
{
    for (;;) {
        int status = av_buffersink_get_frame(sink, frame);
        if (status == AVERROR(EAGAIN) || status == AVERROR_EOF)
            return 0;
        if (status < 0)
            return status;
        if (frame->format != AV_SAMPLE_FMT_FLT || frame->ch_layout.nb_channels != channels)
            return AVERROR_INVALIDDATA;
        if (frame->nb_samples > output_frames - *written)
            return AVERROR(ENOSPC);
        memcpy(output + (size_t)*written * channels, frame->data[0],
               (size_t)frame->nb_samples * channels * sizeof(float));
        *written += frame->nb_samples;
        av_frame_unref(frame);
    }
}

int up_stretch_tempo(const float *input, int input_frames, float *output, int output_frames,
                     int rate, int channels, double initial_speed, int steady_frames, int ramp_frames)
{
    if (rate <= 0 || rate > 192000 || channels < 1 || channels > 2 ||
        input_frames <= 0 || output_frames <= 0 || !isfinite(initial_speed) ||
        initial_speed < 0.9 || initial_speed > 1.1 || steady_frames < 0 || ramp_frames < 0 ||
        ramp_frames > input_frames || steady_frames > input_frames - ramp_frames)
        return AVERROR(EINVAL);

    AVFilterGraph *graph = avfilter_graph_alloc();
    AVFrame *frame = av_frame_alloc();
    AVFilterContext *source = NULL;
    AVFilterContext *tempo = NULL;
    AVFilterContext *sink = NULL;
    int status = AVERROR(ENOMEM);
    int written = 0;
    if (!graph || !frame)
        goto done;
    graph->nb_threads = 1;
    avfilter_graph_set_auto_convert(graph, AVFILTER_AUTO_CONVERT_NONE);
    status = add_source(graph, &source, rate, channels);
    if (status < 0)
        goto done;
    tempo = avfilter_graph_alloc_filter(graph, avfilter_get_by_name("atempo"), "tempo");
    if (!tempo) {
        status = AVERROR(ENOMEM);
        goto done;
    }
    if ((status = av_opt_set_double(tempo, "tempo", initial_speed, AV_OPT_SEARCH_CHILDREN)) < 0 ||
        (status = avfilter_init_dict(tempo, NULL)) < 0 ||
        (status = avfilter_graph_create_filter(&sink, avfilter_get_by_name("abuffersink"),
                                               "pcm_out", NULL, NULL, graph)) < 0 ||
        (status = avfilter_link(source, 0, tempo, 0)) < 0 ||
        (status = avfilter_link(tempo, 0, sink, 0)) < 0 ||
        (status = avfilter_graph_config(graph, NULL)) < 0)
        goto done;

    const int chunk = rate >= 20 ? rate / 20 : 1;
    const int ramp_end = steady_frames + ramp_frames;
    double last_speed = initial_speed;
    for (int offset = 0; offset < input_frames;) {
        int count = input_frames - offset < chunk ? input_frames - offset : chunk;
        int boundary = offset < steady_frames ? steady_frames : ramp_end;
        if (offset < boundary && count > boundary - offset)
            count = boundary - offset;
        double speed = initial_speed;
        if (ramp_frames > 0 && offset >= steady_frames) {
            const double progress = offset >= ramp_end ? 1.0 : (double)(offset - steady_frames) / ramp_frames;
            speed += (1.0 - initial_speed) * progress;
        }
        if (speed != last_speed) {
            char value[24];
            snprintf(value, sizeof(value), "%.8f", speed);
            status = avfilter_process_command(tempo, "tempo", value, NULL, 0, 0);
            if (status < 0)
                goto done;
            last_speed = speed;
        }
        frame->nb_samples = count;
        frame->format = AV_SAMPLE_FMT_FLT;
        frame->sample_rate = rate;
        frame->pts = offset;
        av_channel_layout_default(&frame->ch_layout, channels);
        status = av_frame_get_buffer(frame, 0);
        if (status < 0)
            goto done;
        memcpy(frame->data[0], input + (size_t)offset * channels,
               (size_t)count * channels * sizeof(float));
        status = av_buffersrc_add_frame(source, frame);
        if (status < 0)
            goto done;
        status = collect(sink, frame, output, output_frames, channels, &written);
        if (status < 0)
            goto done;
        offset += count;
    }
    status = av_buffersrc_add_frame(source, NULL);
    if (status >= 0)
        status = collect(sink, frame, output, output_frames, channels, &written);

done:
    av_frame_free(&frame);
    avfilter_graph_free(&graph);
    return status < 0 ? status : written;
}
