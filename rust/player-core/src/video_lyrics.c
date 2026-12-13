#include <libavformat/avformat.h>
#include <libavutil/intreadwrite.h>
#include <libavutil/mathematics.h>
#include <libavutil/mem.h>
#include <libavutil/time.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <stdint.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define MIB (1024LL * 1024LL)
#define INPUT_MAX (256LL * MIB)
#define READ_MAX (512LL * MIB)
#define MAX_PACKETS 500000
#define MAX_CUES 10000
#define MAX_SAMPLE 16384
#define MAX_DVD_SAMPLE 65535
#define DURATION_MAX_MS (30LL * 24 * 60 * 60 * 1000)
typedef struct {
    int fd;
    int64_t length, read, deadline;
} LocalMedia;

static int stop_read(void *opaque) {
    LocalMedia *m = opaque;
    return m->read >= READ_MAX || av_gettime_relative() > m->deadline;
}
static int read_media(void *opaque, uint8_t *out, int count) {
    LocalMedia *m = opaque;
    if (stop_read(m)) return AVERROR_EXIT;
    ssize_t got;
    do { got = read(m->fd, out, count); } while (got < 0 && errno == EINTR);
    if (got < 0) return AVERROR(errno);
    m->read += got;
    return got ? (int)got : AVERROR_EOF;
}
static int64_t seek_media(void *opaque, int64_t pos, int whence) {
    LocalMedia *m = opaque;
    if (whence == AVSEEK_SIZE) return m->length;
    if (stop_read(m)) return AVERROR_EXIT;
    off_t result = lseek(m->fd, pos, whence & ~AVSEEK_FORCE);
    return result < 0 ? AVERROR(errno) : result;
}
static int deny_nested(AVFormatContext *s, AVIOContext **pb, const char *url, int flags, AVDictionary **opts) {
    (void)s; (void)pb; (void)url; (void)flags; (void)opts;
    return AVERROR(EACCES);
}

static int container_allowed(const char *name) {
    const char *allowed[] = {"mov,mp4,m4a,3gp,3g2,mj2", "matroska,webm", "avi", "flv", "asf", "mpegts", "mpeg"};
    for (size_t i = 0; i < sizeof(allowed) / sizeof(*allowed); ++i)
        if (strcmp(name, allowed[i]) == 0) return 1;
    return 0;
}

enum { PLAIN = 1, ASS = 2, MOV = 3, WEBVTT = 4, LYRICS_TAG = 5, TIMED_ID3 = 6, DVD_BITMAP = 7 };
static int caption_kind(enum AVCodecID id) {
    switch (id) {
        case AV_CODEC_ID_SUBRIP:
        case AV_CODEC_ID_TEXT: return PLAIN;
        case AV_CODEC_ID_ASS:
        case AV_CODEC_ID_SSA: return ASS;
        case AV_CODEC_ID_MOV_TEXT: return MOV;
        case AV_CODEC_ID_WEBVTT: return WEBVTT;
        case AV_CODEC_ID_DVD_SUBTITLE: return DVD_BITMAP;
        default: return 0;
    }
}

static int best_caption_track(const AVFormatContext *format) {
    int first_text = -1, bitmap = -1;
    for (unsigned i = 0; i < format->nb_streams; ++i) {
        const AVStream *stream = format->streams[i];
        int kind = caption_kind(stream->codecpar->codec_id);
        if (stream->codecpar->codec_type != AVMEDIA_TYPE_SUBTITLE || !kind) continue;
        if (kind == DVD_BITMAP) {
            if (bitmap < 0 || (stream->disposition & AV_DISPOSITION_DEFAULT)) bitmap = (int)i;
            continue;
        }
        if (stream->disposition & AV_DISPOSITION_DEFAULT) return (int)i;
        if (first_text < 0) first_text = (int)i;
    }
    return first_text < 0 ? bitmap : first_text;
}

static void record_id3(const AVFormatContext *format, const AVPacket *packet,
                       uint8_t *tags, size_t *written, int *count) {
    if (*count >= 16 || packet->stream_index < 0 ||
        (unsigned)packet->stream_index >= format->nb_streams || packet->size < 11 ||
        packet->size > MAX_SAMPLE + 5) return;
    const AVCodecParameters *codec = format->streams[packet->stream_index]->codecpar;
    if (codec->codec_type != AVMEDIA_TYPE_DATA || codec->codec_id != AV_CODEC_ID_TIMED_ID3) return;
    const uint8_t *data = packet->data;
    int size = packet->size;
    if (memcmp(data, "ID3", 3) != 0) {
        // Some MPEG-TS demuxers leave the complete metadata AU cell on the packet.
        if (size < 16 || (data[2] & 0xc0) || AV_RB16(data + 3) != size - 5 ||
            memcmp(data + 5, "ID3", 3) != 0) return;
        data += 5;
        size -= 5;
    }
    if (size > MAX_SAMPLE) return;
    uint8_t *out = tags + *written;
    memset(out, 0, 21);
    out[0] = TIMED_ID3;
    AV_WB32(out + 17, (uint32_t)size);
    memcpy(out + 21, data, size);
    *written += 21 + size;
    ++*count;
}

static int lyrics_tag(const AVFormatContext *format, uint8_t *out, size_t capacity) {
    // Use explicit tags as a secondary source, never the title or generic comments.
    const char *keys[] = {"syncedlyrics", "lyrics", "unsyncedlyrics"};
    for (size_t i = 0; i < sizeof(keys) / sizeof(*keys); ++i) {
        const AVDictionaryEntry *tag = av_dict_get(format->metadata, keys[i], NULL, 0);
        if (!tag || !tag->value) continue;
        const size_t size = strnlen(tag->value, MAX_SAMPLE + 1);
        if (!size || size > MAX_SAMPLE || capacity < 21 + size) continue;
        memset(out, 0, 21);
        out[0] = LYRICS_TAG;
        AV_WB32(out + 17, (uint32_t)size);
        memcpy(out + 21, tag->value, size);
        return (int)(21 + size);
    }
    return 0;
}

/* One text track (default preferred); C only demuxes validated text packet types.
 * Wire records: kind u8, PTS ms u64, duration ms u64, size u32, raw packet bytes (BE). */
int up_extract_video_lyrics(const char *path, uint8_t *out, size_t capacity) {
    int result = 0, packets = 0, cues = 0;
    size_t used = 0, id3_used = 0;
    int id3_count = 0;
    uint8_t *id3 = NULL;
    struct stat st;
    LocalMedia file = {.fd = open(path, O_RDONLY | O_CLOEXEC | O_NONBLOCK)};
    AVFormatContext *format = NULL;
    AVIOContext *reader = NULL;
    AVPacket *packet = NULL;
    const AVInputFormat *demuxer = NULL;
    if (file.fd < 0) return 0;
    if (fstat(file.fd, &st) < 0 || !S_ISREG(st.st_mode) || st.st_size <= 0 || st.st_size > INPUT_MAX) goto done;
    file.length = st.st_size;
    file.deadline = av_gettime_relative() + 6 * 1000000LL;
    uint8_t *buffer = av_malloc(32768);
    if (!buffer) goto done;
    reader = avio_alloc_context(buffer, 32768, 0, &file, read_media, NULL, seek_media);
    if (!reader) { av_free(buffer); goto done; }
    if (av_probe_input_buffer2(reader, &demuxer, "", NULL, 0, 1024 * 1024) < 0 ||
        !demuxer || !container_allowed(demuxer->name)) goto done;

    format = avformat_alloc_context();
    if (!format) goto done;
    format->pb = reader;
    format->flags |= AVFMT_FLAG_CUSTOM_IO;
    format->interrupt_callback = (AVIOInterruptCB){stop_read, &file};
    format->io_open = deny_nested;
    format->max_streams = 64;
    if (avformat_open_input(&format, NULL, demuxer, NULL) < 0) goto done;
    /* Do not avformat_find_stream_info: no audio/video decoding for a lyric import. */
    int track = best_caption_track(format);
    AVRational millisecond = {1, 1000};
    const int64_t shift = format->start_time == AV_NOPTS_VALUE ? 0 : format->start_time / 1000;
    if (strcmp(demuxer->name, "mpegts") == 0)
        id3 = av_malloc(16 * (21 + MAX_SAMPLE));
    packet = av_packet_alloc();
    if (!packet) goto done;
    for (;;) {
        if (stop_read(&file) || ++packets > MAX_PACKETS) {
            if (!used && id3_used && id3_used <= capacity) {
                memcpy(out, id3, id3_used);
                result = (int)id3_used;
            } else if (!used) result = lyrics_tag(format, out, capacity);
            goto done;
        }
        int status = av_read_frame(format, packet);
        if (status == AVERROR_EOF) {
            if (!used && id3_used && id3_used <= capacity) {
                memcpy(out, id3, id3_used);
                result = (int)id3_used;
            } else {
                result = used ? (int)used : lyrics_tag(format, out, capacity);
            }
            break;
        }
        if (status < 0) goto done;
        // FLV onTextData and some MPEG programs announce captions only as packets arrive.
        if (track < 0 && packet->stream_index >= 0 &&
            (unsigned)packet->stream_index < format->nb_streams) {
            const AVCodecParameters *codec = format->streams[packet->stream_index]->codecpar;
            if (codec->codec_type == AVMEDIA_TYPE_SUBTITLE && caption_kind(codec->codec_id))
                track = best_caption_track(format);
        }
        if (track >= 0 && packet->stream_index == track && packet->pts != AV_NOPTS_VALUE && packet->size > 0) {
            const AVStream *selected = format->streams[track];
            const int kind = caption_kind(selected->codecpar->codec_id);
            if (!kind || selected->codecpar->codec_type != AVMEDIA_TYPE_SUBTITLE ||
                selected->time_base.num <= 0 || selected->time_base.den <= 0 ||
                packet->size > (kind == DVD_BITMAP ? MAX_DVD_SAMPLE : MAX_SAMPLE) || ++cues > MAX_CUES) goto done;
            int64_t time = av_rescale_q(packet->pts, selected->time_base, millisecond);
            int64_t duration = packet->duration > 0 ? av_rescale_q(packet->duration, selected->time_base, millisecond) : 0;
            if (time > DURATION_MAX_MS || time < -DURATION_MAX_MS ||
                shift > DURATION_MAX_MS || shift < -DURATION_MAX_MS || duration < 0 || duration > DURATION_MAX_MS) goto done;
            time -= shift;
            if (time >= 0) {
                if (capacity - used < (size_t)(21 + packet->size)) goto done;
                out[used] = (uint8_t)kind;
                AV_WB64(out + used + 1, (uint64_t)time);
                AV_WB64(out + used + 9, (uint64_t)duration);
                AV_WB32(out + used + 17, (uint32_t)packet->size);
                memcpy(out + used + 21, packet->data, packet->size);
                used += 21 + packet->size;
            }
        }
        if (!used && id3) record_id3(format, packet, id3, &id3_used, &id3_count);
        av_packet_unref(packet);
    }
done:
    av_free(id3);
    av_packet_free(&packet);
    avformat_close_input(&format);
    if (reader) { av_freep(&reader->buffer); avio_context_free(&reader); }
    close(file.fd);
    return result;
}
