//! redFlag: the experimental wake engine for OwpenGram.
//!
//! Telegram's own "push connection" already receives updates without Firebase
//! Cloud Messaging while the process is alive. This engine keeps a second, raw
//! TCP probe against the account's server so the process notices that a NAT
//! mapping changed, that a mobile/wifi hand-off happened or that the server
//! closed the idle socket, and wakes the Java layer (`ConnectionsManager
//! .checkConnection()`) immediately instead of waiting for the next timer tick.
//!
//! It deliberately speaks no protocol and sends no bytes: it only supervises
//! reachability. The actual messages are still fetched by the app's own MTProto
//! connection. The engine is optional: when this archive is not built, the Java
//! side falls back to a plain socket supervisor on `Utilities.globalQueue`.

use std::ffi::c_void;
use std::io::ErrorKind;
use std::io::Read;
use std::net::{TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// C callback invoked (from the engine thread) when the app should refresh.
pub type RedFlagWake = extern "C" fn(*mut c_void);

struct Engine {
    running: Arc<AtomicBool>,
    thread: Option<JoinHandle<()>>,
}

static ENGINE: Mutex<Option<Engine>> = Mutex::new(None);
static LAST_WAKE_MILLIS: AtomicI64 = AtomicI64::new(0);
static WAKE_COUNT: AtomicU64 = AtomicU64::new(0);

/// Minimum gap between two wake signals, so a server that closes probe sockets
/// straight away cannot turn into a wake loop.
const WAKE_GAP: Duration = Duration::from_secs(5);
/// A probe connection that lived shorter than this counts as a failed attempt
/// and backs off instead of reconnecting immediately.
const SHORT_CONNECTION: Duration = Duration::from_secs(20);

fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as i64)
        .unwrap_or(0)
}

fn signal(running: &AtomicBool, wake: Option<RedFlagWake>, userdata: usize, last: &mut Instant) {
    if !running.load(Ordering::Relaxed) {
        return;
    }
    let now = Instant::now();
    if now.duration_since(*last) < WAKE_GAP {
        return;
    }
    *last = now;
    WAKE_COUNT.fetch_add(1, Ordering::Relaxed);
    LAST_WAKE_MILLIS.store(now_millis(), Ordering::Relaxed);
    if let Some(callback) = wake {
        callback(userdata as *mut c_void);
    }
}

fn worker(
    host: String,
    port: u16,
    running: Arc<AtomicBool>,
    wake: Option<RedFlagWake>,
    userdata: usize,
) {
    let mut backoff = 1u64;
    let mut last_signal = Instant::now() - WAKE_GAP;

    while running.load(Ordering::Relaxed) {
        let mut connection: Option<TcpStream> = None;
        if let Ok(addresses) = (host.as_str(), port).to_socket_addrs() {
            for address in addresses {
                if !running.load(Ordering::Relaxed) {
                    return;
                }
                if let Ok(stream) = TcpStream::connect_timeout(&address, Duration::from_secs(10)) {
                    connection = Some(stream);
                    break;
                }
            }
        }

        if let Some(mut stream) = connection {
            let connected_at = Instant::now();
            let _ = stream.set_nodelay(true);
            let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
            let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));
            signal(&running, wake, userdata, &mut last_signal);

            let mut buffer = [0u8; 1024];
            loop {
                if !running.load(Ordering::Relaxed) {
                    return;
                }
                match stream.read(&mut buffer) {
                    Ok(0) => break,
                    Ok(read) => {
                        if read > 0 {
                            signal(&running, wake, userdata, &mut last_signal);
                        }
                    }
                    Err(error) => match error.kind() {
                        ErrorKind::WouldBlock | ErrorKind::TimedOut | ErrorKind::Interrupted => {
                            continue
                        }
                        _ => break,
                    },
                }
            }

            // The probe dropped. That is the signal the Java layer needs: the
            // app's MTProto connection is probably stale too, so reconnect now.
            signal(&running, wake, userdata, &mut last_signal);
            if connected_at.elapsed() >= SHORT_CONNECTION {
                backoff = 1;
            } else {
                backoff = (backoff * 2).min(30);
            }
        }

        for _ in 0..(backoff * 10) {
            if !running.load(Ordering::Relaxed) {
                return;
            }
            thread::sleep(Duration::from_millis(100));
        }
        backoff = (backoff * 2).min(30);
    }
}

/// Starts the engine. Returns 0 on success, a negative value on bad input.
///
/// `host` is a UTF-8 buffer owned by the caller and only read during this call.
#[no_mangle]
pub extern "C" fn redflag_start(
    host: *const u8,
    host_len: usize,
    port: u16,
    wake: Option<RedFlagWake>,
    userdata: *mut c_void,
) -> i32 {
    if host.is_null() || host_len == 0 || port == 0 {
        return -1;
    }
    let bytes = unsafe { std::slice::from_raw_parts(host, host_len) };
    let Ok(host_name) = std::str::from_utf8(bytes) else {
        return -2;
    };
    if host_name.is_empty() {
        return -2;
    }

    redflag_stop();

    let running = Arc::new(AtomicBool::new(true));
    let thread_running = Arc::clone(&running);
    let host_name = host_name.to_owned();
    // Cast outside the closure: a raw pointer is not `Send`.
    let userdata = userdata as usize;
    let handle = thread::Builder::new()
        .name("redflag-wake".into())
        .spawn(move || worker(host_name, port, thread_running, wake, userdata));

    let Ok(handle) = handle else {
        return -3;
    };
    let mut engine = match ENGINE.lock() {
        Ok(engine) => engine,
        Err(poisoned) => poisoned.into_inner(),
    };
    *engine = Some(Engine {
        running,
        thread: Some(handle),
    });
    0
}

/// Stops the engine without blocking the caller. The worker checks `running`
/// every 100 ms (and during a connect attempt) and then exits on its own.
#[no_mangle]
pub extern "C" fn redflag_stop() -> i32 {
    let engine = {
        let mut guard = match ENGINE.lock() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        guard.take()
    };
    match engine {
        Some(engine) => {
            engine.running.store(false, Ordering::SeqCst);
            drop(engine.thread);
            1
        }
        None => 0,
    }
}

#[no_mangle]
pub extern "C" fn redflag_is_running() -> i32 {
    let guard = match ENGINE.lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    };
    match guard.as_ref() {
        Some(engine) if engine.running.load(Ordering::Relaxed) => 1,
        _ => 0,
    }
}

#[no_mangle]
pub extern "C" fn redflag_last_wake_millis() -> i64 {
    LAST_WAKE_MILLIS.load(Ordering::Relaxed)
}

#[no_mangle]
pub extern "C" fn redflag_wake_count() -> u64 {
    WAKE_COUNT.load(Ordering::Relaxed)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reports_stopped_by_default() {
        assert_eq!(redflag_stop(), 0);
        assert_eq!(redflag_is_running(), 0);
        assert_eq!(redflag_start(std::ptr::null(), 0, 443, None, std::ptr::null_mut()), -1);
    }
}
