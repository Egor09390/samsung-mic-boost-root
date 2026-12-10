#include <ctype.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <unistd.h>

#include <linux/ioctl.h>
#include <sound/asound.h>
#include <sound/tlv.h>

#ifndef SNDRV_CTL_ELEM_ACCESS_TLV_READ
#define SNDRV_CTL_ELEM_ACCESS_TLV_READ (1 << 4)
#endif

static void print_json_escaped(const char *s) {
    putchar('"');
    for (; *s; ++s) {
        unsigned char c = (unsigned char)*s;
        if (c == '"' || c == '\\') {
            putchar('\\');
            putchar(c);
        } else if (c == '\n') {
            fputs("\\n", stdout);
        } else if (c == '\r') {
            fputs("\\r", stdout);
        } else if (c == '\t') {
            fputs("\\t", stdout);
        } else if (c < 0x20) {
            printf("\\u%04x", c);
        } else {
            putchar(c);
        }
    }
    putchar('"');
}

static int ci_contains(const char *haystack, const char *needle) {
    if (!haystack || !needle) return 0;
    size_t nlen = strlen(needle);
    if (nlen == 0) return 1;
    for (const char *p = haystack; *p; ++p) {
        size_t i = 0;
        while (i < nlen && p[i] && tolower((unsigned char)p[i]) == tolower((unsigned char)needle[i])) {
            ++i;
        }
        if (i == nlen) return 1;
    }
    return 0;
}

static int is_capture_gain_candidate(const char *name) {
    static const char *const forbidden[] = {
        "switch", "mux", "select", "mode", "enable", "route", "filter", "hpf",
        "clock", "rate", "slot", "format", "sidetone", "comp", "delay",
        "ramp", "threshold", "hold", "attack", "release", "biquad", "eq",
        "rx", "spk", "speaker", "ear", "rcv", "receiver", "hph", "headphone",
        "headset", "playback", "out", "loopback", "call", "incall", "voip",
        "bt", "sco", "fm", "a2dp", "hdmi", "usb", "iir"
    };
    for (size_t i = 0; i < sizeof(forbidden) / sizeof(forbidden[0]); ++i) {
        if (ci_contains(name, forbidden[i])) return 0;
    }

    static const char *const gain_words[] = {"volume", "gain", "boost", "amp", "pga"};
    int has_gain = 0;
    for (size_t i = 0; i < sizeof(gain_words) / sizeof(gain_words[0]); ++i) {
        if (ci_contains(name, gain_words[i])) {
            has_gain = 1;
            break;
        }
    }
    if (!has_gain) return 0;

    static const char *const capture_words[] = {
        "mic", "adc", "dec", "in1", "in2", "in3", "in4", "dmic", "amic", "tx", "cap", "rec"
    };
    for (size_t i = 0; i < sizeof(capture_words) / sizeof(capture_words[0]); ++i) {
        if (ci_contains(name, capture_words[i])) return 1;
    }
    return 0;
}

typedef struct {
    int has_tlv;
    int32_t min_db_x100;
    int32_t step_db_x100;
    int32_t max_db_x100;
} TlvDbInfo;

static void parse_tlv_block(const uint32_t *tlv, size_t words, int64_t min_val, int64_t max_val, TlvDbInfo *out) {
    if (words < 2) return;
    uint32_t type = tlv[0];
    uint32_t bytes = tlv[1];
    if (type == SNDRV_CTL_TLVT_CONTAINER) {
        size_t offset = 2;
        size_t total_words = 2 + (bytes / 4);
        if (total_words > words) total_words = words;
        while (offset + 2 <= total_words) {
            uint32_t sub_bytes = tlv[offset + 1];
            size_t sub_words = 2 + ((sub_bytes + 3) / 4);
            if (offset + sub_words > total_words) break;
            parse_tlv_block(&tlv[offset], sub_words, min_val, max_val, out);
            if (out->has_tlv) return;
            offset += sub_words;
        }
        return;
    }
    if (type == SNDRV_CTL_TLVT_DB_SCALE && words >= 4) {
        int32_t min_db = (int32_t)tlv[2];
        int32_t step_db = (int32_t)(tlv[3] & 0xffffu);
        if (step_db > 0) {
            out->has_tlv = 1;
            out->min_db_x100 = min_db;
            out->step_db_x100 = step_db;
            int64_t span = max_val - min_val;
            out->max_db_x100 = (int32_t)(min_db + span * step_db);
        }
    } else if ((type == SNDRV_CTL_TLVT_DB_MINMAX || type == SNDRV_CTL_TLVT_DB_MINMAX_MUTE) && words >= 4) {
        int32_t min_db = (int32_t)tlv[2];
        int32_t max_db = (int32_t)tlv[3];
        int64_t span = max_val - min_val;
        if (span > 0 && max_db > min_db) {
            out->has_tlv = 1;
            out->min_db_x100 = min_db;
            out->max_db_x100 = max_db;
            out->step_db_x100 = (int32_t)((max_db - min_db) / span);
        }
    }
}

static void read_tlv_info(int fd, const struct snd_ctl_elem_info *info, TlvDbInfo *out) {
    memset(out, 0, sizeof(*out));
    if (!(info->access & SNDRV_CTL_ELEM_ACCESS_TLV_READ)) return;
    uint32_t buf[64];
    memset(buf, 0, sizeof(buf));
    struct snd_ctl_tlv *tlv = (struct snd_ctl_tlv *)malloc(sizeof(struct snd_ctl_tlv) + sizeof(buf));
    if (!tlv) return;
    tlv->numid = info->id.numid;
    tlv->length = sizeof(buf);
    if (ioctl(fd, SNDRV_CTL_IOCTL_TLV_READ, tlv) == 0) {
        int64_t min_v = (info->type == SNDRV_CTL_ELEM_TYPE_INTEGER64) ? info->value.integer64.min : info->value.integer.min;
        int64_t max_v = (info->type == SNDRV_CTL_ELEM_TYPE_INTEGER64) ? info->value.integer64.max : info->value.integer.max;
        parse_tlv_block(tlv->tlv, tlv->length / 4, min_v, max_v, out);
    }
    free(tlv);
}

static int cmd_probe(int include_all) {
    printf("{\"cards\":[");
    int first_card = 1;

    for (int card = 0; card < 16; ++card) {
        char path[64];
        snprintf(path, sizeof(path), "/dev/snd/controlC%d", card);
        int fd = open(path, O_RDONLY);
        if (fd < 0) continue;

        struct snd_ctl_card_info cinfo;
        memset(&cinfo, 0, sizeof(cinfo));
        if (ioctl(fd, SNDRV_CTL_IOCTL_CARD_INFO, &cinfo) < 0) {
            close(fd);
            continue;
        }

        struct snd_ctl_elem_list elist;
        memset(&elist, 0, sizeof(elist));
        if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_LIST, &elist) < 0) {
            close(fd);
            continue;
        }

        struct snd_ctl_elem_id *ids = NULL;
        if (elist.count > 0) {
            ids = (struct snd_ctl_elem_id *)calloc(elist.count, sizeof(struct snd_ctl_elem_id));
            if (!ids) {
                close(fd);
                return 1;
            }
            elist.offset = 0;
            elist.space = elist.count;
            elist.pids = ids;
            if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_LIST, &elist) < 0) {
                free(ids);
                close(fd);
                continue;
            }
        }

        if (!first_card) putchar(',');
        first_card = 0;
        printf("{\"card\":%d,\"id\":", card);
        print_json_escaped((const char *)cinfo.id);
        printf(",\"name\":");
        print_json_escaped((const char *)cinfo.name);
        printf(",\"totalControls\":%u,\"controls\":[", elist.used);

        int first_ctl = 1;
        for (uint32_t i = 0; i < elist.used; ++i) {
            struct snd_ctl_elem_info info;
            memset(&info, 0, sizeof(info));
            info.id = ids[i];
            if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info) < 0) continue;

            if (info.type != SNDRV_CTL_ELEM_TYPE_INTEGER && info.type != SNDRV_CTL_ELEM_TYPE_INTEGER64) {
                continue;
            }
            if (!(info.access & SNDRV_CTL_ELEM_ACCESS_READ) || !(info.access & SNDRV_CTL_ELEM_ACCESS_WRITE)) {
                continue;
            }
            if (info.access & SNDRV_CTL_ELEM_ACCESS_INACTIVE) {
                continue;
            }

            const char *name = (const char *)info.id.name;
            int candidate = is_capture_gain_candidate(name);
            if (!include_all && !candidate) continue;

            struct snd_ctl_elem_value val;
            memset(&val, 0, sizeof(val));
            val.id = info.id;
            if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_READ, &val) < 0) continue;

            TlvDbInfo tlv;
            read_tlv_info(fd, &info, &tlv);

            int64_t min_v = (info.type == SNDRV_CTL_ELEM_TYPE_INTEGER64) ? info.value.integer64.min : info.value.integer.min;
            int64_t max_v = (info.type == SNDRV_CTL_ELEM_TYPE_INTEGER64) ? info.value.integer64.max : info.value.integer.max;
            int64_t step_v = (info.type == SNDRV_CTL_ELEM_TYPE_INTEGER64) ? info.value.integer64.step : info.value.integer.step;
            uint32_t count = info.count;
            if (count > 16) count = 16;

            if (!first_ctl) putchar(',');
            first_ctl = 0;
            printf("{\"numid\":%u,\"name\":", info.id.numid);
            print_json_escaped(name);
            printf(",\"candidate\":%s,\"min\":%lld,\"max\":%lld,\"step\":%lld,\"count\":%u,\"values\":[",
                   candidate ? "true" : "false",
                   (long long)min_v,
                   (long long)max_v,
                   (long long)step_v,
                   info.count);
            for (uint32_t c = 0; c < count; ++c) {
                if (c > 0) putchar(',');
                long long v = (info.type == SNDRV_CTL_ELEM_TYPE_INTEGER64)
                    ? (long long)val.value.integer64.value[c]
                    : (long long)val.value.integer.value[c];
                printf("%lld", v);
            }
            printf("],\"hasTlv\":%s,\"minDbX100\":%d,\"stepDbX100\":%d,\"maxDbX100\":%d}",
                   tlv.has_tlv ? "true" : "false",
                   tlv.min_db_x100,
                   tlv.step_db_x100,
                   tlv.max_db_x100);
        }
        printf("]}");

        free(ids);
        close(fd);
    }
    printf("]}\n");
    return 0;
}

static int apply_control_by_name(int fd, const char *name, const long long *desired, size_t n_desired) {
    struct snd_ctl_elem_list elist;
    memset(&elist, 0, sizeof(elist));
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_LIST, &elist) < 0 || elist.count == 0) return -1;

    struct snd_ctl_elem_id *ids = (struct snd_ctl_elem_id *)calloc(elist.count, sizeof(struct snd_ctl_elem_id));
    if (!ids) return -1;
    elist.offset = 0;
    elist.space = elist.count;
    elist.pids = ids;
    if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_LIST, &elist) < 0) {
        free(ids);
        return -1;
    }

    int rc = -2;
    size_t target_len = strlen(name);
    for (uint32_t i = 0; i < elist.used; ++i) {
        size_t ctl_len = strnlen((const char *)ids[i].name, sizeof(ids[i].name));
        if (ctl_len != target_len || memcmp(ids[i].name, name, ctl_len) != 0) continue;

        struct snd_ctl_elem_info info;
        memset(&info, 0, sizeof(info));
        info.id = ids[i];
        if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info) < 0) {
            rc = -3;
            break;
        }
        if (info.type != SNDRV_CTL_ELEM_TYPE_INTEGER && info.type != SNDRV_CTL_ELEM_TYPE_INTEGER64) {
            rc = -4;
            break;
        }

        struct snd_ctl_elem_value val;
        memset(&val, 0, sizeof(val));
        val.id = info.id;
        if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_READ, &val) < 0) {
            rc = -5;
            break;
        }

        int64_t min_v = (info.type == SNDRV_CTL_ELEM_TYPE_INTEGER64) ? info.value.integer64.min : info.value.integer.min;
        int64_t max_v = (info.type == SNDRV_CTL_ELEM_TYPE_INTEGER64) ? info.value.integer64.max : info.value.integer.max;
        uint32_t count = info.count > 16 ? 16 : info.count;
        for (uint32_t c = 0; c < count; ++c) {
            long long v = (c < n_desired) ? desired[c] : desired[n_desired - 1];
            if (v < min_v) v = min_v;
            if (v > max_v) v = max_v;
            if (info.type == SNDRV_CTL_ELEM_TYPE_INTEGER64) {
                val.value.integer64.value[c] = (int64_t)v;
            } else {
                val.value.integer.value[c] = (long)v;
            }
        }
        if (ioctl(fd, SNDRV_CTL_IOCTL_ELEM_WRITE, &val) < 0) {
            rc = -6;
        } else {
            rc = 0;
        }
        break;
    }

    free(ids);
    return rc;
}

static int cmd_apply_stdin(int card) {
    char path[64];
    snprintf(path, sizeof(path), "/dev/snd/controlC%d", card);
    int fd = open(path, O_RDWR);
    if (fd < 0) {
        fprintf(stderr, "open %s failed: %s\n", path, strerror(errno));
        return 2;
    }

    char line[512];
    int applied = 0;
    int failed = 0;
    while (fgets(line, sizeof(line), stdin)) {
        size_t len = strlen(line);
        while (len > 0 && (line[len - 1] == '\n' || line[len - 1] == '\r')) {
            line[--len] = '\0';
        }
        if (len == 0) continue;

        char *tab = strchr(line, '\t');
        if (!tab) continue;
        *tab = '\0';
        const char *name = line;
        char *vals_str = tab + 1;

        long long vals[16];
        size_t n = 0;
        char *saveptr = NULL;
        for (char *tok = strtok_r(vals_str, ",", &saveptr); tok && n < 16; tok = strtok_r(NULL, ",", &saveptr)) {
            vals[n++] = strtoll(tok, NULL, 10);
        }
        if (n == 0) continue;

        if (apply_control_by_name(fd, name, vals, n) == 0) {
            applied++;
        } else {
            failed++;
        }
    }

    close(fd);
    printf("{\"applied\":%d,\"failed\":%d}\n", applied, failed);
    return failed > 0 && applied == 0 ? 3 : 0;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: micctl probe [--all] | apply-stdin <card>\n");
        return 1;
    }
    if (strcmp(argv[1], "probe") == 0) {
        int include_all = (argc >= 3 && strcmp(argv[2], "--all") == 0);
        return cmd_probe(include_all);
    }
    if (strcmp(argv[1], "apply-stdin") == 0 && argc >= 3) {
        int card = atoi(argv[2]);
        return cmd_apply_stdin(card);
    }
    fprintf(stderr, "unknown command\n");
    return 1;
}
