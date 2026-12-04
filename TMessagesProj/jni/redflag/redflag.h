#ifndef OWPENGRAM_REDFLAG_H
#define OWPENGRAM_REDFLAG_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* redFlag's Rust wake engine. All functions are safe to call when the optional
 * archive was not built into libtmessages; only the JNI bridge calls them. */
typedef void (*redflag_wake_callback)(void *userdata);

int32_t redflag_start(const uint8_t *host, size_t host_len, uint16_t port,
                      redflag_wake_callback wake, void *userdata);
int32_t redflag_stop(void);
int32_t redflag_is_running(void);
int64_t redflag_last_wake_millis(void);
uint64_t redflag_wake_count(void);

#ifdef __cplusplus
}
#endif

#endif /* OWPENGRAM_REDFLAG_H */
