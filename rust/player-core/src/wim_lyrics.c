/* Restrict the wimlib read-only API to one small, ordinary lyric file. */
#ifndef _POSIX_C_SOURCE
#define _POSIX_C_SOURCE 200809L
#endif
#include "wimlib.h"
#include <fcntl.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>
#include <strings.h>
#include <sys/stat.h>
#include <unistd.h>

#define MAX_WIM (24ULL << 30)
#define MAX_INDEX (32ULL << 20)
#define MAX_XML (4ULL << 20)
#define MAX_METADATA (64ULL << 20)
#define MAX_SOLID_RESOURCE (8ULL << 30)
#define MAX_LYRIC (1024ULL * 1024)
#define MAX_ENTRIES 200000U
#define MAX_IMAGES 32U
#define MAX_PATH_BYTES 4096U
#define MAX_NAME_BYTES 255U

static pthread_once_t wim_init = PTHREAD_ONCE_INIT;
static int init_result;

static void init_wim(void)
{
    init_result = wimlib_global_init(WIMLIB_INIT_FLAG_ASSUME_UTF8 |
                                    WIMLIB_INIT_FLAG_DEFAULT_CASE_SENSITIVE);
}

static uint64_t little(const uint8_t *p, unsigned size)
{
    uint64_t n = 0;
    for (unsigned k = 0; k < size; k++)
        n |= (uint64_t)p[k] << (k * 8);
    return n;
}

static bool safe_resource(const uint8_t *p, uint64_t archive_size, uint64_t cap, bool required)
{
    uint64_t packed = little(p, 7);
    uint64_t offset = little(p + 8, 8);
    uint64_t unpacked = little(p + 16, 8);
    if (packed == 0)
        return !required && offset == 0 && unpacked == 0;
    return packed <= cap && unpacked > 0 && unpacked <= cap &&
           offset >= 208 && offset <= archive_size && packed <= archive_size - offset;
}

static bool safe_wim_header(const char *file)
{
    uint8_t header[208];
    struct stat info;
    int fd = open(file, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0)
        return false;
    bool valid = fstat(fd, &info) == 0 && S_ISREG(info.st_mode) && info.st_size >= 208 &&
                 (uint64_t)info.st_size <= MAX_WIM &&
                 pread(fd, header, sizeof(header), 0) == (ssize_t)sizeof(header);
    close(fd);
    if (!valid)
        return false;
    uint64_t flags = little(header + 16, 4);
    uint64_t version = little(header + 12, 4);
    uint64_t chunks = little(header + 20, 4);
    uint64_t images = little(header + 44, 4);
    return memcmp(header, "MSWIM\0\0\0", 8) == 0 && little(header + 8, 4) == 208 &&
           (version == 0x10d00 || version == 0xe00) && (flags & 0x78) == 0 &&
           chunks <= (64ULL << 20) && little(header + 40, 2) == 1 && little(header + 42, 2) == 1 &&
           images >= 1 && images <= MAX_IMAGES &&
           safe_resource(header + 48, (uint64_t)info.st_size, MAX_INDEX, true) &&
           safe_resource(header + 72, (uint64_t)info.st_size, MAX_XML, true) &&
           safe_resource(header + 96, (uint64_t)info.st_size, MAX_METADATA, false);
}

struct quotas {
    uint64_t metadata;
    uint64_t last_solid_offset;
    uint64_t file_size;
    unsigned count;
    int source_fd;
};

static int check_metadata(const struct wimlib_resource_entry *resource, void *context)
{
    struct quotas *quota = context;
    if (++quota->count > MAX_ENTRIES)
        return 1;
    if (resource->is_metadata) {
        if (resource->uncompressed_size > MAX_METADATA - quota->metadata)
            return 1;
        quota->metadata += resource->uncompressed_size;
    }
    // Solid ESD resources override the archive-level chunk length in a 16-byte header.
    // Bound the actual decompressor window and chunk table before reading any image tree.
    if (resource->packed) {
        uint64_t offset = resource->raw_resource_offset_in_wim;
        uint64_t packed = resource->raw_resource_compressed_size;
        if (offset < 208 || packed < 16 || offset >= quota->file_size || packed > quota->file_size - offset ||
            resource->raw_resource_uncompressed_size > MAX_SOLID_RESOURCE)
            return 1;
        if (offset != quota->last_solid_offset) {
            uint8_t raw[16];
            if (pread(quota->source_fd, raw, sizeof(raw), (off_t)offset) != (ssize_t)sizeof(raw))
                return 1;
            uint64_t size = little(raw, 8), chunks = little(raw + 8, 4), codec = little(raw + 12, 4);
            if (size != resource->raw_resource_uncompressed_size || chunks == 0 || chunks > (64ULL << 20) ||
                (chunks & (chunks - 1)) != 0 || codec > 3 || (size + chunks - 1) / chunks > 1000000U)
                return 1;
            quota->last_solid_offset = offset;
        }
    }
    return 0;
}

struct candidate {
    unsigned count;
    int current_image;
    int image;
    unsigned rank;
    size_t depth;
    char path[MAX_PATH_BYTES + 1];
    char name[MAX_NAME_BYTES + 1];
};

static bool safe_name(const char *name, size_t n)
{
    if (n == 0 || (n == 1 && name[0] == '.') ||
        (n == 2 && name[0] == '.' && name[1] == '.'))
        return false;
    for (size_t i = 0; i < n; i++) {
        unsigned char c = (unsigned char)name[i];
        if (c < 32 || c == 127 || c == '\\' || c == '/' || c == ':')
            return false;
    }
    return true;
}

static bool safe_path(const char *path, size_t len, const char *name)
{
    if (len == 0 || path[0] != '/')
        return false;
    for (size_t i = 1, start = 1; i <= len; i++) {
        if (i == len || path[i] == '/') {
            if (!safe_name(path + start, i - start))
                return false;
            if (i == len)
                return strcmp(path + start, name) == 0;
            start = i + 1;
        }
    }
    return false;
}

static unsigned candidate_rank(const char *name)
{
    static const char *const timed[] = {
        ".lrc", ".ttml", ".spl", ".srt", ".ass", ".ssa", ".vtt", ".webvtt",
        ".elrc", ".lrcx", ".lrcutf8", ".krc", ".qrc", ".yrc", ".trc", ".wsy"
    };
    const char *suffix = strrchr(name, '.');
    if (!suffix || suffix == name)
        return 0;
    for (size_t i = 0; i < sizeof(timed) / sizeof(*timed); i++) {
        if (strcasecmp(timed[i], suffix) == 0)
            return (size_t)(suffix - name) == 6 && strncasecmp(name, "lyrics", 6) == 0 ? 3 : 2;
    }
    if (strcasecmp(name, "lyrics.txt") == 0 || strcasecmp(name, "lyric.txt") == 0)
        return 1;
    return 0;
}

static int match_entry(const struct wimlib_dir_entry *entry, void *context)
{
    struct candidate *best = context;
    if (++best->count > MAX_ENTRIES || entry->depth > 80)
        return 1;
    /* No directories, symlinks/reparse points, special or encrypted files, alternate streams. */
    if (!entry->filename || !entry->full_path ||
        (entry->attributes & (WIMLIB_FILE_ATTRIBUTE_DIRECTORY | WIMLIB_FILE_ATTRIBUTE_REPARSE_POINT |
                              WIMLIB_FILE_ATTRIBUTE_DEVICE | WIMLIB_FILE_ATTRIBUTE_ENCRYPTED |
                              WIMLIB_FILE_ATTRIBUTE_OFFLINE)) != 0 ||
        entry->num_named_streams != 0 || entry->reparse_tag != 0 ||
        (entry->unix_mode != 0 && !S_ISREG(entry->unix_mode)))
        return 0;
    const struct wimlib_resource_entry *data = &entry->streams[0].resource;
    if (data->is_missing || data->is_metadata || data->is_spanned ||
        data->uncompressed_size == 0 || data->uncompressed_size > MAX_LYRIC ||
        (data->packed && data->raw_resource_uncompressed_size > MAX_SOLID_RESOURCE))
        return 0;
    size_t name_len = strnlen(entry->filename, MAX_NAME_BYTES + 1);
    size_t path_len = strnlen(entry->full_path, MAX_PATH_BYTES + 1);
    if (name_len > MAX_NAME_BYTES || path_len > MAX_PATH_BYTES ||
        !safe_name(entry->filename, name_len) || !safe_path(entry->full_path, path_len, entry->filename))
        return 0;
    unsigned rank = candidate_rank(entry->filename);
    if (!rank || rank < best->rank ||
        (rank == best->rank && (best->current_image > best->image ||
         (entry->depth > best->depth || (entry->depth == best->depth &&
          strcmp(entry->full_path, best->path) >= 0)))))
        return 0;
    best->depth = entry->depth;
    best->image = best->current_image;
    best->rank = rank;
    memcpy(best->name, entry->filename, name_len + 1);
    memcpy(best->path, entry->full_path, path_len + 1);
    return 0;
}

/* scratch is a unique empty directory created inside the app's private cache. */
int up_extract_wim_lyric(const char *file, const char *scratch, char *name, size_t capacity)
{
    if (!file || !scratch || !name || capacity < MAX_NAME_BYTES + 1 || !safe_wim_header(file))
        return 0;
    if (pthread_once(&wim_init, init_wim) != 0 || init_result != 0)
        return 0;
    WIMStruct *wim = NULL;
    if (wimlib_open_wim(file, WIMLIB_OPEN_FLAG_ERROR_IF_SPLIT, &wim) != 0)
        return 0;
    struct wimlib_wim_info info;
    struct quotas quota = {0};
    struct candidate selected = {0};
    int ok = 0;
    struct stat source_info;
    quota.source_fd = open(file, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    if (quota.source_fd < 0 || fstat(quota.source_fd, &source_info) != 0 || !S_ISREG(source_info.st_mode))
        goto finish;
    quota.file_size = (uint64_t)source_info.st_size;
    if (wimlib_get_wim_info(wim, &info) != 0 ||
        info.image_count < 1 || info.image_count > MAX_IMAGES || info.total_parts != 1 ||
        wimlib_iterate_lookup_table(wim, 0, check_metadata, &quota) != 0)
        goto finish;
    for (int image = 1; image <= (int)info.image_count; image++) {
        selected.current_image = image;
        if (wimlib_iterate_dir_tree(wim, image, WIMLIB_WIM_ROOT_PATH,
                WIMLIB_ITERATE_DIR_TREE_FLAG_RECURSIVE, match_entry, &selected) != 0)
            goto finish;
    }
    if (selected.rank == 0)
        goto finish;
    const char *paths[] = {selected.path};
    int flags = WIMLIB_EXTRACT_FLAG_NO_PRESERVE_DIR_STRUCTURE | WIMLIB_EXTRACT_FLAG_NO_ACLS |
                WIMLIB_EXTRACT_FLAG_NO_ATTRIBUTES | WIMLIB_EXTRACT_FLAG_NORPFIX;
    if (wimlib_extract_paths(wim, selected.image, scratch, paths, 1, flags) == 0) {
        memcpy(name, selected.name, strlen(selected.name) + 1);
        ok = 1;
    }
finish:
    if (quota.source_fd >= 0)
        close(quota.source_fd);
    wimlib_free(wim);
    return ok;
}
