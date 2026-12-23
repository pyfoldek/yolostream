use std::{
    collections::HashMap,
    os::raw::{c_char, c_int},
    sync::{LockResult, RwLock, RwLockReadGuard},
};

use chrono::{DateTime, Utc};
use futures::Future;
use http::request::Request;
use jni::{
    objects::{GlobalRef, JObject},
    JNIEnv,
};
use once_cell::sync::Lazy;
use serde::{Deserialize, Serialize};
use strum::IntoEnumIterator;

use stremio_core::{
    models::{ctx::Ctx, streaming_server::StreamingServer},
    runtime::{Env, EnvFuture, EnvFutureExt, TryEnvFuture},
};

use crate::env::{fetch, set_java_vm, KotlinClassName, Storage};

#[cfg(debug_assertions)]
pub(crate) const ENV_LOG_TAG: &str = "AndroidEnv";

pub(crate) const PANIC_LOG_TAG: &str = "core_panic";
pub(crate) const LOG_TAG: &str = "tracing_subscriber";

static CONCURRENT_RUNTIME: Lazy<RwLock<tokio::runtime::Runtime>> = Lazy::new(|| {
    RwLock::new(
        tokio::runtime::Builder::new_multi_thread()
            .thread_name("CONCURRENT_RUNTIME_THREAD")
            .worker_threads(30)
            .enable_all()
            .build()
            .expect("CONCURRENT_RUNTIME create failed"),
    )
});
static SEQUENTIAL_RUNTIME: Lazy<RwLock<tokio::runtime::Runtime>> = Lazy::new(|| {
    RwLock::new(
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(1)
            .thread_name("SEQUENTIAL_RUNTIME_THREAD")
            .enable_all()
            .build()
            .expect("SEQUENTIAL_RUNTIME create failed"),
    )
});
static KOTLIN_CLASSES: Lazy<RwLock<HashMap<KotlinClassName, GlobalRef>>> =
    Lazy::new(Default::default);
static STORAGE: Lazy<RwLock<Option<Storage>>> = Lazy::new(Default::default);

#[derive(Debug, Clone, Copy)]
#[repr(u8)]
pub enum AndroidLogPriority {
    /// ANDROID_LOG_UNKNOWN = 0,
    Unknown = 0,
    /// ANDROID_LOG_DEFAULT,
    Default = 1,
    /// ANDROID_LOG_VERBOSE,
    Verbose = 2,
    /// ANDROID_LOG_DEBUG,
    Debug = 3,
    /// ANDROID_LOG_INFO,
    Info = 4,
    /// ANDROID_LOG_WARN,
    Warn = 5,
    /// ANDROID_LOG_ERROR,
    Error = 6,
    /// ANDROID_LOG_FATAL,
    Fatal = 7,
    /// ANDROID_LOG_SILENT
    Silent = 8,
}

impl AndroidLogPriority {
    #[inline]
    pub fn as_i32(&self) -> i32 {
        i32::from(*self as u8)
    }
}
extern "C" {
    pub(crate) fn __android_log_write(
        prio: c_int,
        tag: *const c_char,
        text: *const c_char,
    ) -> c_int;
}

/// # Returns
/// `Ok(())` - if message was written to the log
/// `Err(-xx)` - `-EPERM`` if it was not
pub(crate) fn android_log_write(
    priority: AndroidLogPriority,
    tag: &str,
    message: &str,
) -> Result<(), i32> {
    use std::ffi::CString;
    let tag = CString::new(tag).unwrap();
    let message = CString::new(message).unwrap();

    // Returns
    // 1 if the message was written to the log, or -EPERM if it was not; see __android_log_is_loggable().
    let ret =
        unsafe { __android_log_write(priority.as_i32() as c_int, tag.as_ptr(), message.as_ptr()) };

    if ret == 1 {
        Ok(())
    } else {
        Err(ret)
    }
}

pub enum AndroidEnv {}

impl AndroidEnv {
    pub fn init(env: &JNIEnv, storage: JObject) -> TryEnvFuture<()> {
        *KOTLIN_CLASSES.write().expect("KOTLIN_CLASSES write failed") =
            load_kotlin_classes(env).expect("kotlin classes load failed");
        set_java_vm(env.get_java_vm().expect("JavaVM get failed"));
        *STORAGE.write().expect("STORAGE write failed") =
            Some(Storage::new(env, storage).expect("Create Storage failed"));

        async {
            Self::migrate_storage_schema().await?;

            Ok(())
        }
        .boxed_env()
    }
    pub fn kotlin_classes<'a>(
    ) -> LockResult<RwLockReadGuard<'a, HashMap<KotlinClassName, GlobalRef>>> {
        KOTLIN_CLASSES.read()
    }
    pub fn exec_sync<F: Future>(future: F) -> F::Output {
        SEQUENTIAL_RUNTIME
            .read()
            .expect("SEQUENTIAL_RUNTIME read failed")
            .block_on(future)
    }
    pub fn random_buffer(len: usize) -> Vec<u8> {
        let mut buffer = vec![0u8; len];
        getrandom::fill(buffer.as_mut_slice()).expect("getrandom failed");
        buffer
    }
}

impl Env for AndroidEnv {
    fn fetch<IN: Serialize + Send + 'static, OUT: for<'de> Deserialize<'de> + Send + 'static>(
        request: Request<IN>,
    ) -> TryEnvFuture<OUT> {
        fetch(request)
    }
    fn get_storage<T: for<'de> Deserialize<'de> + Send + 'static>(
        key: &str,
    ) -> TryEnvFuture<Option<T>> {
        let storage = STORAGE.read().expect("STORAGE read failed");
        let storage = storage.as_ref().expect("STORAGE not initialized");
        storage.get::<T>(key)
    }
    fn set_storage<T: Serialize>(key: &str, value: Option<&T>) -> TryEnvFuture<()> {
        let storage = STORAGE.read().expect("STORAGE read failed");
        let storage = storage.as_ref().expect("STORAGE not initialized");
        storage.set::<T>(key, value)
    }
    fn exec_concurrent<F: Future<Output = ()> + Send + 'static>(future: F) {
        CONCURRENT_RUNTIME
            .read()
            .expect("CONCURRENT_RUNTIME read failed")
            .spawn(future);
    }
    fn exec_sequential<F: Future<Output = ()> + Send + 'static>(future: F) {
        SEQUENTIAL_RUNTIME
            .read()
            .expect("SEQUENTIAL_RUNTIME read failed")
            .spawn(future);
    }
    fn now() -> DateTime<Utc> {
        Utc::now()
    }
    fn flush_analytics() -> EnvFuture<'static, ()> {
        // nothing is ever collected
        futures::future::ready(()).boxed_env()
    }
    fn analytics_context(
        _ctx: &Ctx,
        _streaming_server: &StreamingServer,
        _path: &str,
    ) -> serde_json::Value {
        serde_json::Value::Null
    }
    #[cfg(debug_assertions)]
    fn log(message: String) {
        let _ret = android_log_write(AndroidLogPriority::Debug, ENV_LOG_TAG, &message).inspect_err(|err| {
            tracing::error!("Failed to log debug message via android_log_write and AndroidLogPriority::Debug: {err}")
        });
    }
}

fn load_kotlin_classes(env: &JNIEnv) -> jni::errors::Result<HashMap<KotlinClassName, GlobalRef>> {
    KotlinClassName::iter()
        .map(|class_name| {
            env.find_class(class_name.value())
                .and_then(|class| env.new_global_ref(class))
                .map(|global_ref| (class_name, global_ref))
        })
        .collect::<Result<HashMap<_, _>, _>>()
}
