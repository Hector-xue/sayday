//! 日日说原生推理插件：前端 → Rust 命令 → Kotlin（onnxruntime-android / AudioRecord）。
//!
//! Rust 这层只做转发；参数和返回值原样透传 JSON，便于前端直接用。
//! 非安卓平台一律返回 Unsupported，前端回退到 WASM。

use serde::Serialize;
use serde_json::Value;
use tauri::{
    plugin::{Builder, TauriPlugin},
    Manager, Runtime,
};

#[cfg(target_os = "android")]
use tauri::plugin::PluginHandle;

#[cfg(target_os = "android")]
const PLUGIN_IDENTIFIER: &str = "com.ivyea.sayday.infer";

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("原生推理只在安卓上可用")]
    Unsupported,
    #[cfg(target_os = "android")]
    #[error(transparent)]
    PluginInvoke(#[from] tauri::plugin::mobile::PluginInvokeError),
}

impl Serialize for Error {
    fn serialize<S: serde::Serializer>(&self, serializer: S) -> std::result::Result<S::Ok, S::Error> {
        serializer.serialize_str(&self.to_string())
    }
}

pub type Result<T> = std::result::Result<T, Error>;

#[cfg(target_os = "android")]
pub struct Infer<R: Runtime>(PluginHandle<R>);

// fn() -> R 形式的 PhantomData 无条件 Send + Sync，app.manage 才能通过
#[cfg(not(target_os = "android"))]
pub struct Infer<R: Runtime>(std::marker::PhantomData<fn() -> R>);

impl<R: Runtime> Infer<R> {
    #[cfg(target_os = "android")]
    fn call(&self, cmd: &str, args: Value) -> Result<Value> {
        Ok(self.0.run_mobile_plugin(cmd, args)?)
    }

    #[cfg(not(target_os = "android"))]
    fn call(&self, _cmd: &str, _args: Value) -> Result<Value> {
        Err(Error::Unsupported)
    }
}

/// 载入音素模型；本机还没有时先下载（可能要几分钟），所以是 async：不能卡住主线程
#[tauri::command]
async fn load_model<R: Runtime>(app: tauri::AppHandle<R>, threads: Option<u32>) -> Result<Value> {
    app.state::<Infer<R>>()
        .inner()
        .call("loadModel", serde_json::json!({ "threads": threads.unwrap_or(4) }))
}

/// 音素模型在不在本机、下载进度
#[tauri::command]
async fn model_status<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("modelStatus", serde_json::json!({}))
}

/// 后台下载音素模型（马上返回）；auto：自动预下，用流量时不下
#[tauri::command]
async fn model_fetch<R: Runtime>(app: tauri::AppHandle<R>, auto: Option<bool>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("modelFetch", serde_json::json!({ "auto": auto.unwrap_or(false) }))
}

#[tauri::command]
fn run<R: Runtime>(app: tauri::AppHandle<R>, audio: String) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("infer", serde_json::json!({ "audio": audio }))
}

#[tauri::command]
fn record_start<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("recordStart", serde_json::json!({}))
}

/// 系统栏（状态栏、手势条）占的高度，单位 CSS 像素
#[tauri::command]
async fn insets<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("insets", serde_json::json!({}))
}

/// 状态栏 / 导航栏图标颜色跟随页面深浅
#[tauri::command]
async fn set_bars<R: Runtime>(app: tauri::AppHandle<R>, dark: bool) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("setBars", serde_json::json!({ "dark": dark }))
}

/// 录音中的当前音量（0~1），界面轮询它让话筒外圈跟着声音跳
#[tauri::command]
fn record_level<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("recordLevel", serde_json::json!({}))
}

#[tauri::command]
fn record_stop<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("recordStop", serde_json::json!({}))
}

/// 系统 TTS 朗读任意英文（AI 回复、日记）；读完才返回
#[tauri::command]
async fn speak<R: Runtime>(app: tauri::AppHandle<R>, text: String, lang: Option<String>, rate: Option<f32>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call(
        "speak",
        serde_json::json!({ "text": text, "lang": lang.unwrap_or_else(|| "en-GB".into()), "rate": rate.unwrap_or(0.95) }),
    )
}

#[tauri::command]
fn speak_stop<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("speakStop", serde_json::json!({}))
}

/// 导出备份写进系统“下载”目录（WebView 不处理网页触发的下载）
#[tauri::command]
fn save_to_downloads<R: Runtime>(app: tauri::AppHandle<R>, name: String, mime: Option<String>, data: String, replace: Option<bool>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call(
        "saveToDownloads",
        serde_json::json!({ "name": name, "mime": mime.unwrap_or_else(|| "application/json".into()), "data": data, "replace": replace.unwrap_or(false) }),
    )
}

/// 支持页：收款码图片存进相册（base64 PNG）
#[tauri::command]
fn save_image<R: Runtime>(app: tauri::AppHandle<R>, name: String, data: String) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("saveImage", serde_json::json!({ "name": name, "mime": "image/png", "data": data }))
}

/// 用别的 App 打开链接（weixin:// 等）；返回 { ok }
#[tauri::command]
fn open_url<R: Runtime>(app: tauri::AppHandle<R>, url: String) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("openUrl", serde_json::json!({ "url": url }))
}

/// 设置页：桌面小组件个数、能否一键添加、系统通知开关
#[tauri::command]
fn system_status<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("systemStatus", serde_json::json!({}))
}

/// 请求把小组件放到桌面；返回 { ok }
#[tauri::command]
fn pin_widget<R: Runtime>(app: tauri::AppHandle<R>, kind: Option<String>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("pinWidget", serde_json::json!({ "kind": kind.unwrap_or_else(|| "classic".into()) }))
}

/// 打开系统里本 App 的通知设置
#[tauri::command]
fn open_notify_settings<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("openNotifySettings", serde_json::json!({}))
}

/// 小组件按钮打开 App 时带的动作（practice / episode / words），取一次就清掉；返回 { action }
#[tauri::command]
fn take_action<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("takeAction", serde_json::json!({}))
}

/// 通知里做题：交一批题和出题时间（都是 JSON 字符串）
#[tauri::command]
fn quiz_set<R: Runtime>(app: tauri::AppHandle<R>, questions: String, times: String) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("quizSet", serde_json::json!({ "questions": questions, "times": times }))
}

/// 取走通知里答过的题；返回 { answers: JSON 字符串 }
#[tauri::command]
fn quiz_drain<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("quizDrain", serde_json::json!({}))
}

/// 马上弹一轮题（设置页试用）
#[tauri::command]
fn quiz_test<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("quizTest", serde_json::json!({}))
}

/// 桌面小组件的内容（网页算好：连续天数、今天练没练、一个在学的词），原样交给 Kotlin
#[tauri::command]
fn update_widget<R: Runtime>(app: tauri::AppHandle<R>, widget: Value) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("updateWidget", widget)
}

/// 应用内更新：开始下载新版安装包（后台进行，立即返回当前状态）
#[tauri::command]
fn update_start<R: Runtime>(app: tauri::AppHandle<R>, urls: Vec<String>, sha256: String, size: u64, version: String) -> Result<Value> {
    app.state::<Infer<R>>().inner().call(
        "updateStart",
        serde_json::json!({ "urls": urls, "sha256": sha256, "size": size, "version": version }),
    )
}

/// 当前装的版本 + 下载进度
#[tauri::command]
fn update_status<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("updateStatus", serde_json::json!({}))
}

/// 打开系统安装器（没有“安装未知应用”权限时先跳到授权页）
#[tauri::command]
async fn update_install<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("updateInstall", serde_json::json!({}))
}

/// 面对面同步出码时列出本机所有局域网地址（手机自己开热点时 Rust 那边猜不到）；返回 { addrs }
#[tauri::command]
fn lan_addrs<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("lanAddrs", serde_json::json!({}))
}

/// 听学：把整轮讲解脚本交给原生前台播放服务（锁屏、后台都接着播）
#[tauri::command]
async fn listen_start<R: Runtime>(app: tauri::AppHandle<R>, tracks: String, rate: Option<f32>, repeat: Option<bool>) -> Result<Value> {
    app.state::<Infer<R>>()
        .inner()
        .call("listenStart", serde_json::json!({ "tracks": tracks, "rate": rate.unwrap_or(1.0), "repeat": repeat.unwrap_or(true) }))
}

/// 听学：播放 / 暂停 / 上一个 / 下一个 / 跳到第几个 / 语速 / 定时关闭 / 停止
#[tauri::command]
async fn listen_control<R: Runtime>(app: tauri::AppHandle<R>, action: String, value: Option<f64>) -> Result<Value> {
    app.state::<Infer<R>>()
        .inner()
        .call("listenControl", serde_json::json!({ "action": action, "value": value.unwrap_or(0.0) }))
}

#[tauri::command]
async fn listen_state<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("listenState", serde_json::json!({}))
}

/// 取走后台播放时记下的“听完的词”（JSON 数组字符串）
#[tauri::command]
fn listen_drain<R: Runtime>(app: tauri::AppHandle<R>) -> Result<Value> {
    app.state::<Infer<R>>().inner().call("listenDrain", serde_json::json!({}))
}

pub fn init<R: Runtime>() -> TauriPlugin<R> {
    Builder::new("sayday-infer")
        .invoke_handler(tauri::generate_handler![load_model, model_status, model_fetch, run, record_start, record_level, record_stop, insets, set_bars, speak, speak_stop, save_to_downloads, update_widget, update_start, update_status, update_install, save_image, open_url, system_status, pin_widget, open_notify_settings, quiz_set, quiz_drain, quiz_test, take_action, lan_addrs, listen_start, listen_control, listen_state, listen_drain])
        .setup(|app, _api| {
            #[cfg(target_os = "android")]
            let infer = Infer(_api.register_android_plugin(PLUGIN_IDENTIFIER, "InferPlugin")?);
            #[cfg(not(target_os = "android"))]
            let infer = Infer::<R>(std::marker::PhantomData);
            app.manage(infer);
            Ok(())
        })
        .build()
}
