use futures::future;
use http::{Method, Request};
use jni::{objects::JValue, JavaVM};
use once_cell::sync::OnceCell;
use serde::{Deserialize, Serialize};
use serde_json::Deserializer;
use stremio_core::runtime::{EnvError, EnvFutureExt, TryEnvFuture};

use crate::env::{AndroidEnv, KotlinClassName};

static JAVA_VM: OnceCell<JavaVM> = OnceCell::new();

pub(crate) fn set_java_vm(java_vm: JavaVM) {
    let _ = JAVA_VM.set(java_vm);
}

/// Every request goes through `Core.fetch` in Kotlin: one place for DNS, proxy, cache and the journal.
pub fn fetch<IN: Serialize + Send + 'static, OUT: for<'de> Deserialize<'de> + Send + 'static>(
    request: Request<IN>,
) -> TryEnvFuture<OUT> {
    let (parts, body) = request.into_parts();
    let body = match serde_json::to_string(&body) {
        Ok(body) if body != "null" && parts.method != Method::GET => body.into_bytes(),
        Ok(_) => vec![],
        Err(error) => return future::err(EnvError::Serde(error.to_string())).boxed_env(),
    };
    let method = parts.method.to_string();
    let url = parts.uri.to_string();

    let fut = async move {
        let answer = tokio::task::spawn_blocking(move || call(&method, &url, &body))
            .await
            .map_err(|error| EnvError::Fetch(error.to_string()))?
            .map_err(|error| EnvError::Fetch(error.to_string()))?;
        // the first byte tells an answer from an error
        let data = match answer.split_first() {
            Some((0, data)) => data,
            Some((_, message)) => {
                return Err(EnvError::Fetch(
                    String::from_utf8_lossy(message).into_owned(),
                ))
            }
            None => return Err(EnvError::Fetch("Empty answer".to_owned())),
        };
        let mut deserializer = Deserializer::from_slice(data);
        serde_path_to_error::deserialize::<_, OUT>(&mut deserializer)
            .map_err(|error| EnvError::Serde(error.to_string()))
    };

    fut.boxed_env()
}

fn call(method: &str, url: &str, body: &[u8]) -> jni::errors::Result<Vec<u8>> {
    let env = JAVA_VM
        .get()
        .expect("JAVA_VM not initialized")
        .attach_current_thread_permanently()?;
    let method = env.auto_local(env.new_string(method)?);
    let url = env.auto_local(env.new_string(url)?);
    let body = env.auto_local(env.byte_array_from_slice(body)?);
    let classes = AndroidEnv::kotlin_classes().expect("KOTLIN_CLASSES read failed");
    let class = classes
        .get(&KotlinClassName::Core)
        .expect("Core class not loaded");
    let result = env
        .call_static_method(
            class,
            "fetch",
            "(Ljava/lang/String;Ljava/lang/String;[B)[B",
            &[
                JValue::from(method.as_obj()),
                JValue::from(url.as_obj()),
                JValue::from(body.as_obj()),
            ],
        )
        .and_then(|value| value.l());
    if env.exception_check()? {
        env.exception_clear()?;
    }
    let result = env.auto_local(result?);
    env.convert_byte_array(result.as_obj().into_inner())
}
