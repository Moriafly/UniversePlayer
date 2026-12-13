/* GNU LibreDWG child library is linked only into this optional plugin. */
#ifndef _POSIX_C_SOURCE
#define _POSIX_C_SOURCE 200809L
#endif
#include "dwg.h"
#include "dwg_api.h"
#include <fcntl.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define MAX_INPUT (8U * 1024 * 1024)
#define MAX_OUTPUT (1024U * 1024)
#define MAX_RECORD 65536U
#define MAX_OBJECTS 50000U
#define MAX_TEXTS 12000U

static pthread_mutex_t parse_lock = PTHREAD_MUTEX_INITIALIZER;
static const char protocol[] = "UNIDWG1";

static int safe_input(const char *path)
{
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
    if (fd < 0)
        return 0;
    char head[6];
    struct stat info;
    int ok = fstat(fd, &info) == 0 && S_ISREG(info.st_mode) &&
             info.st_size >= 32 && (uint64_t)info.st_size <= MAX_INPUT &&
             pread(fd, head, sizeof(head), 0) == (ssize_t)sizeof(head);
    close(fd);
    if (!ok)
        return 0;
    static const char *const accepted[] = {
        "AC1012", "AC1014", "AC1015", "AC1018", "AC1021", "AC1024", "AC1027", "AC1032",
    };
    for (size_t i = 0; i < sizeof(accepted) / sizeof(*accepted); i++)
        if (memcmp(head, accepted[i], sizeof(head)) == 0)
            return 1;
    return 0;
}

struct output {
    uint8_t *bytes;
    size_t size;
    size_t capacity;
    unsigned scanned;
    unsigned texts;
};

static int append_entity(struct output *out, const Dwg_Object *obj)
{
    if (++out->scanned > MAX_OBJECTS)
        return 0;
    if (obj->supertype != DWG_SUPERTYPE_ENTITY || !obj->tio.entity)
        return 1;
    const char *type = NULL, *field = "text_value";
    void *entity = NULL;
    uint8_t kind = 0;
    switch (obj->fixedtype) {
    case DWG_TYPE_TEXT:
        type = "TEXT";
        entity = obj->tio.entity->tio.TEXT;
        break;
    case DWG_TYPE_MTEXT:
        type = "MTEXT";
        field = "text";
        entity = obj->tio.entity->tio.MTEXT;
        kind = 1;
        break;
    case DWG_TYPE_ATTRIB:
        if (obj->tio.entity->tio.ATTRIB && !(obj->tio.entity->tio.ATTRIB->flags & 1)) {
            type = "ATTRIB";
            entity = obj->tio.entity->tio.ATTRIB;
            kind = obj->tio.entity->tio.ATTRIB->mtext_type > 1 ? 1 : 0;
        }
        break;
    default:
        return 1;
    }
    if (!type || !entity)
        return 1;

    char *text = NULL;
    int owned = 0;
    if (!dwg_dynapi_entity_utf8text(entity, type, field, &text, &owned, NULL) || !text) {
        if (owned) free(text);
        return 1;
    }
    size_t length = strnlen(text, MAX_RECORD + 1);
    int ok = 1;
    if (length != 0) {
        if (length > MAX_RECORD || out->capacity - out->size < length + 5 || ++out->texts > MAX_TEXTS) {
            ok = 0;
        } else {
            uint8_t *dest = out->bytes + out->size;
            *dest++ = kind;
            for (unsigned i = 0; i < 4; i++)
                *dest++ = (uint8_t)(length >> (8 * i));
            memcpy(dest, text, length);
            out->size += length + 5;
        }
    }
    if (owned) free(text);
    return ok;
}

static int scan_layout(struct output *out, Dwg_Object *space)
{
    if (!space || space->fixedtype != DWG_TYPE_BLOCK_HEADER || !space->tio.object ||
        !space->tio.object->tio.BLOCK_HEADER)
        return 1;
    unsigned space_owned = space->tio.object->tio.BLOCK_HEADER->num_owned;
    if (space_owned > MAX_OBJECTS)
        return 0;
    if (space_owned == 0 && space->parent->header.version >= R_2004)
        return 1;
    for (Dwg_Object *obj = get_first_owned_entity(space); obj != NULL;
         obj = get_next_owned_entity(space, obj)) {
        if (!append_entity(out, obj))
            return 0;
        if (obj->supertype != DWG_SUPERTYPE_ENTITY || !obj->tio.entity ||
            (obj->fixedtype != DWG_TYPE_INSERT && obj->fixedtype != DWG_TYPE_MINSERT))
            continue;
        unsigned owned;
        if (obj->fixedtype == DWG_TYPE_INSERT) {
            if (!obj->tio.entity->tio.INSERT || !obj->tio.entity->tio.INSERT->has_attribs)
                continue;
            owned = obj->tio.entity->tio.INSERT->num_owned;
        } else {
            if (!obj->tio.entity->tio.MINSERT || !obj->tio.entity->tio.MINSERT->has_attribs)
                continue;
            owned = obj->tio.entity->tio.MINSERT->num_owned;
        }
        if (owned > MAX_OBJECTS)
            return 0;
        if (owned == 0 && obj->parent->header.version >= R_2004)
            continue;
        for (Dwg_Object *attr = get_first_owned_subentity(obj); attr && attr->fixedtype == DWG_TYPE_ATTRIB;) {
            if (!append_entity(out, attr))
                return 0;
            if (obj->parent->header.version <= R_2000 && attr->index + 1 >= obj->parent->num_objects)
                break;
            attr = get_next_owned_subentity(obj, attr);
        }
    }
    return 1;
}

size_t up_read_dwg_records(const char *path, uint8_t *bytes, size_t capacity)
{
    if (!path || !bytes || capacity < sizeof(protocol) + 2 || !safe_input(path))
        return 0;
    if (pthread_mutex_lock(&parse_lock) != 0)
        return 0;
    Dwg_Data dwg = {0};
    struct output out = {bytes, sizeof(protocol) + 2, capacity > MAX_OUTPUT ? MAX_OUTPUT : capacity, 0, 0};
    int error = dwg_read_file(path, &dwg);
    size_t result = 0;
    if (error >= DWG_ERR_CRITICAL || dwg.num_objects == 0 || dwg.num_objects > MAX_OBJECTS)
        goto finish;
    memcpy(bytes, protocol, sizeof(protocol)); // includes the terminating zero byte
    unsigned codepage = dwg.header.version >= R_2007 ? 0 : dwg.header.codepage;
    bytes[sizeof(protocol)] = (uint8_t)codepage;
    bytes[sizeof(protocol) + 1] = (uint8_t)(codepage >> 8);
    Dwg_Object *model = dwg_model_space_object(&dwg);
    Dwg_Object *paper = dwg_paper_space_object(&dwg);
    if (scan_layout(&out, model) && (paper == model || scan_layout(&out, paper)) && out.texts > 0)
        result = out.size;
finish:
    dwg_free(&dwg);
    pthread_mutex_unlock(&parse_lock);
    return result;
}
