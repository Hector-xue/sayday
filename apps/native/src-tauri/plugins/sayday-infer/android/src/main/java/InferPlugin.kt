package com.ivyea.sayday.infer

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.Manifest
import android.app.Activity
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.core.app.NotificationManagerCompat
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import android.util.Base64
import app.tauri.PermissionState
import app.tauri.annotation.Command
import app.tauri.annotation.InvokeArg
import app.tauri.annotation.Permission
import app.tauri.annotation.PermissionCallback
import app.tauri.annotation.TauriPlugin
import app.tauri.plugin.Invoke
import app.tauri.plugin.JSObject
import app.tauri.plugin.Plugin
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

@InvokeArg
class QuizArgs {
  /** 题目 JSON 数组（见 Quiz.kt） */
  var questions: String = "[]"
  /** 出题时间 JSON 数组（毫秒时间戳） */
  var times: String = "[]"
}

@InvokeArg
class LoadArgs {
  var threads: Int = 4
}

@InvokeArg
class FetchArgs {
  /** 自动预下（今天页打开时）：用流量时不下，等连上 Wi-Fi 或用户手动点 */
  var auto: Boolean = false
}

@InvokeArg
class SaveArgs {
  lateinit var name: String
  var mime: String = "application/json"
  /** 文件内容的 base64 */
  lateinit var data: String
  /** 覆盖这个 App 之前写过的同名文件（自动备份用，不越攒越多）；找不到（比如重装过）就新建 */
  var replace: Boolean = false
}

@InvokeArg
class UrlArgs {
  lateinit var url: String
}

@InvokeArg
class SpeakArgs {
  lateinit var text: String
  var lang: String = "en-GB"
  var rate: Float = 0.95f
}

@InvokeArg
class WidgetArgs {
  var date: String = ""
  var streak: Int = 0
  /** 标题行（“本周 3/4 天”这类），网页算好；空 = 老逻辑按 streak 拼 */
  var head: String = ""
  /** head 有效到哪天（本周日，yyyy-MM-dd）；过了这天 head 作废 */
  var headUntil: String = ""
  var practiced: Boolean = false
  var main: String = ""
  var sub: String = ""
  var word: String = ""
  var meaning: String = ""
  /** 新版小组件的全部内容（JSON，见 Widgets.kt） */
  var json: String = ""
}

@InvokeArg
class PinArgs {
  var kind: String = "classic"
}

@InvokeArg
class BarsArgs {
  /** 页面当前是深色底：状态栏 / 导航栏图标要用浅色 */
  var dark: Boolean = false
}

@InvokeArg
class UpdateArgs {
  /** 依次尝试的下载地址（本站镜像在前，GitHub 兜底） */
  var urls: Array<String> = arrayOf()
  var sha256: String = ""
  var size: Long = 0
  var version: String = ""
}

@InvokeArg
class ListenStartArgs {
  /** 整轮讲解脚本（JSON 数组，见 Listen.kt / 网页 listen-player.ts） */
  var tracks: String = "[]"
  var rate: Float = 1f
  /** 听完一轮从头再来 */
  var repeat: Boolean = true
}

@InvokeArg
class ListenControlArgs {
  /** play / pause / next / prev / seek / rate / sleep / stop */
  var action: String = ""
  /** seek 的词序号、rate 的语速、sleep 的分钟数 */
  var value: Double = 0.0
}

@InvokeArg
class RunArgs {
  /** 已归一化的 16kHz 单声道音频，float32 小端序的 base64 */
  lateinit var audio: String
}

/**
 * 原生音素推理 + 录音。
 *
 * 模型不打进 APK（不然每次更新都要多下 86MB，而模型很少换）：第一次用时从门户下载（gzip 压缩的，约 86MB；
 * 门户不通再从 GitHub 下原文件），按指纹校验后存进 filesDir。ORT 从文件路径建会话可以内存映射，比把 122MB 读进 ByteArray 省一半内存。
 * 以前的版本从 APK 拷出来的那份，指纹对得上就接着用，升级不用重下。
 * 音频和 logits 都走 base64 编码的 float32：JSON 数组要大好几倍，序列化也慢。
 */
@TauriPlugin(permissions = [Permission(strings = [Manifest.permission.RECORD_AUDIO], alias = "microphone")])
class InferPlugin(private val activity: Activity) : Plugin(activity) {
  private val worker = Executors.newSingleThreadExecutor()
  private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
  private var session: OrtSession? = null
  private var threads = 0

  @Volatile private var recording = false
  // 录音中最近一段（0.1 秒）的音量，0~1，给话筒外圈的跳动用
  @Volatile private var level = 0f
  private var recorder: AudioRecord? = null
  private var pcm = ByteArrayOutputStream()
  private var recThread: Thread? = null

  private fun onWorker(invoke: Invoke, what: String, block: () -> Unit) {
    worker.execute {
      try {
        block()
      } catch (e: Throwable) {
        invoke.reject("$what：${e.javaClass.simpleName}: ${e.message}")
      }
    }
  }

  companion object {
    // 音素模型（口音微调版，Release「model-phone-ftall」）。换模型要连评分校准表 calib.json 一起换，并改这里的指纹和地址
    // （ci.yml 会核对这里的指纹和它下载的那份一致）
    const val MODEL_SHA256 = "fb7686d1a479ddc0da84bd1dd5bc87d8f212dd83e8bc41190b7c471b8c89d849"
    val MODEL_URLS = listOf(
      // 门户：gzip 压缩过（scripts/deploy-demo.sh 放的），目录名带指纹前缀
      "https://sayday.ivyea.com/asr/phone-ctc-${MODEL_SHA256.take(8)}/phone_ctc.int8.onnx.gz",
      "https://github.com/Hector-xue/sayday/releases/download/model-phone-ftall/phone_ctc.ftall.int8.onnx",
    )
  }

  private val modelLock = Any()
  // 下载进度（给 modelStatus 读；不走 worker 线程，下载时也能马上答）
  @Volatile private var dlState = "idle"
  @Volatile private var dlGot = 0L
  @Volatile private var dlTotal = 0L
  @Volatile private var dlError = ""

  private fun sha256(f: File): String {
    val md = java.security.MessageDigest.getInstance("SHA-256")
    f.inputStream().use { input -> val buf = ByteArray(1 shl 20); while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
    return md.digest().joinToString("") { "%02x".format(it) }
  }

  private val modelPath get() = File(activity.filesDir, "models/phone_ctc.int8.onnx")
  private val modelStamp get() = File(activity.filesDir, "models/phone_ctc.sha256")

  /** 本机已有、指纹对得上的模型（没有返回 null）。算过一次指纹就记下来，之后只比记下的 */
  private fun modelReady(): File? {
    val f = modelPath
    if (!f.exists()) return null
    if (modelStamp.exists() && modelStamp.readText() == MODEL_SHA256) return f
    if (sha256(f) == MODEL_SHA256) { modelStamp.writeText(MODEL_SHA256); return f }
    return null
  }

  /** 拿到模型文件：本机没有就下载（门户 → GitHub），边下边算指纹，对上才换进去 */
  private fun modelFile(): File {
    synchronized(modelLock) {
      modelReady()?.let { dlState = "cached"; return it }
      val f = modelPath
      f.parentFile?.mkdirs()
      modelStamp.delete()
      val tmp = File(f.path + ".part")
      var last: Throwable? = null
      for (url in MODEL_URLS) {
        try {
          dlState = "downloading"; dlGot = 0; dlTotal = 0; dlError = ""
          val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 30_000; instanceFollowRedirects = true
          }
          try {
            if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
            dlTotal = conn.contentLengthLong.coerceAtLeast(0)
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val counted = object : java.io.FilterInputStream(conn.inputStream) {
              override fun read(b: ByteArray, off: Int, len: Int): Int { val n = super.read(b, off, len); if (n > 0) dlGot += n; return n }
              override fun read(): Int { val c = super.read(); if (c >= 0) dlGot++; return c }
            }
            val input = if (url.endsWith(".gz")) java.util.zip.GZIPInputStream(counted, 1 shl 16) else counted
            input.use { inp ->
              tmp.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n); out.write(buf, 0, n) }
              }
            }
            val got = md.digest().joinToString("") { "%02x".format(it) }
            if (got != MODEL_SHA256) throw java.io.IOException("下载的模型指纹不对（$got）")
          } finally { conn.disconnect() }
          f.delete()
          if (!tmp.renameTo(f)) throw IllegalStateException("模型文件替换失败")
          modelStamp.writeText(MODEL_SHA256)
          dlState = "cached"
          return f
        } catch (e: Throwable) {
          last = e
          tmp.delete()
          android.util.Log.w("sayday", "模型下载失败 $url：${e.javaClass.simpleName}: ${e.message}")
        }
      }
      dlState = "error"
      dlError = "发音模型下载失败：${last?.javaClass?.simpleName}: ${last?.message}（检查网络后再试）"
      throw IllegalStateException(dlError)
    }
  }

  /** 正在用流量（不是 Wi-Fi）：自动预下就先不下 */
  private fun metered(): Boolean {
    val cm = activity.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return false
    return cm.isActiveNetworkMetered
  }

  /** 模型状态：cached（本机有了）/ missing / downloading（got、total 是下载的字节数）/ error */
  @Command
  fun modelStatus(invoke: Invoke) {
    val ret = JSObject()
    val state = when {
      dlState == "downloading" -> "downloading"
      dlState == "cached" -> "cached"
      modelPath.exists() && modelStamp.exists() && modelStamp.readText() == MODEL_SHA256 -> "cached"
      dlState == "error" -> "error"
      // 旧版本从 APK 拷出来的那份还没核对过指纹：当作有，真用时 modelReady 会核对
      modelPath.exists() -> "cached"
      else -> "missing"
    }
    ret.put("state", state)
    ret.put("got", dlGot)
    ret.put("total", dlTotal)
    ret.put("error", dlError)
    ret.put("metered", metered())
    invoke.resolve(ret)
  }

  /** 后台下载模型（马上返回，进度看 modelStatus）。auto 且在用流量时不下 */
  @Command
  fun modelFetch(invoke: Invoke) {
    val args = invoke.parseArgs(FetchArgs::class.java)
    val ret = JSObject()
    if (args.auto && metered() && modelPath.length() == 0L) { ret.put("started", false); ret.put("reason", "metered"); invoke.resolve(ret); return }
    Thread { try { modelFile() } catch (_: Throwable) {} }.apply { isDaemon = true; name = "model-fetch" }.start()
    ret.put("started", true)
    invoke.resolve(ret)
  }

  @Command
  fun loadModel(invoke: Invoke) {
    onWorker(invoke, "模型载入失败") {
      val args = invoke.parseArgs(LoadArgs::class.java)
      val t0 = SystemClock.elapsedRealtime()
      val file = modelFile()
      val tCopy = SystemClock.elapsedRealtime() - t0
      session?.close()
      val opts = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(args.threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
      }
      session = env.createSession(file.path, opts)
      threads = args.threads
      val ret = JSObject()
      ret.put("copyMs", tCopy)
      ret.put("createMs", SystemClock.elapsedRealtime() - t0 - tCopy)
      ret.put("threads", threads)
      ret.put("cores", Runtime.getRuntime().availableProcessors())
      ret.put("device", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}")
      invoke.resolve(ret)
    }
  }

  @Command
  fun infer(invoke: Invoke) {
    onWorker(invoke, "推理失败") {
      val s = session ?: throw IllegalStateException("模型还没载入")
      val args = invoke.parseArgs(RunArgs::class.java)
      val bytes = Base64.decode(args.audio, Base64.NO_WRAP)
      val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
      val n = fb.remaining()
      val input = FloatBuffer.allocate(n).put(fb).also { it.rewind() }
      val t0 = SystemClock.elapsedRealtime()
      OnnxTensor.createTensor(env, input, longArrayOf(1, n.toLong())).use { tensor ->
        s.run(mapOf("input_values" to tensor)).use { res ->
          val inferMs = SystemClock.elapsedRealtime() - t0
          val out = res[0] as OnnxTensor
          val shape = out.info.shape
          val logits = out.floatBuffer
          val bb = ByteBuffer.allocate(logits.remaining() * 4).order(ByteOrder.LITTLE_ENDIAN)
          bb.asFloatBuffer().put(logits)
          val ret = JSObject()
          ret.put("logits", Base64.encodeToString(bb.array(), Base64.NO_WRAP))
          ret.put("frames", shape[1])
          ret.put("vocab", shape[2])
          ret.put("inferMs", inferMs)
          ret.put("threads", threads)
          invoke.resolve(ret)
        }
      }
    }
  }

  @Command
  fun recordStart(invoke: Invoke) {
    if (getPermissionState("microphone") != PermissionState.GRANTED) {
      requestPermissionForAlias("microphone", invoke, "afterMicPermission")
      return
    }
    startRecording(invoke)
  }

  // 权限回调按名字反射查找，保持 public 最稳
  @PermissionCallback
  fun afterMicPermission(invoke: Invoke) {
    if (getPermissionState("microphone") == PermissionState.GRANTED) startRecording(invoke)
    else invoke.reject("没有麦克风权限：请在系统设置里允许“日日说”使用麦克风")
  }

  private fun startRecording(invoke: Invoke) {
    try {
      val sr = 16000
      val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
      // VOICE_RECOGNITION：多数机型会关掉自动增益和降噪，更接近原声，适合发音评测
      val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, sr))
      if (r.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("AudioRecord 初始化失败")
      pcm = ByteArrayOutputStream()
      recorder = r
      recording = true
      r.startRecording()
      recThread = thread(name = "sayday-rec") {
        val buf = ByteArray(3200)
        while (recording) {
          val n = r.read(buf, 0, buf.size)
          if (n > 0) {
            synchronized(pcm) { pcm.write(buf, 0, n) }
            var sum = 0.0
            var i = 0
            while (i + 1 < n) { val s = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xff)).toShort() / 32768.0; sum += s * s; i += 2 }
            level = Math.sqrt(sum / (n / 2)).toFloat()
          }
        }
      }
      invoke.resolve()
    } catch (e: Throwable) {
      invoke.reject("录音启动失败：${e.message}")
    }
  }

  // 安卓 15 起 App 强制铺满全屏（画到状态栏、手势条后面），但 WebView 报给网页的 safe-area-inset 是 0。
  // 网页启动和尺寸变化时来问这里：现查窗口的系统栏高度（单位 dp = CSS 像素），不挂监听、不改系统默认的分发
  @Command
  fun insets(invoke: Invoke) {
    activity.runOnUiThread {
      val ret = JSObject()
      val wi = ViewCompat.getRootWindowInsets(activity.window.decorView)
      val d = activity.resources.displayMetrics.density
      if (wi != null) {
        val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        ret.put("top", (b.top / d).toDouble())
        ret.put("bottom", (b.bottom / d).toDouble())
        ret.put("left", (b.left / d).toDouble())
        ret.put("right", (b.right / d).toDouble())
      }
      invoke.resolve(ret)
    }
  }

  /** 状态栏 / 导航栏图标颜色跟着页面深浅走（浅色底用深色图标） */
  @Command
  fun setBars(invoke: Invoke) {
    val args = invoke.parseArgs(BarsArgs::class.java)
    activity.runOnUiThread {
      val c = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
      c.isAppearanceLightStatusBars = !args.dark
      c.isAppearanceLightNavigationBars = !args.dark
      invoke.resolve()
    }
  }

  @Command
  fun recordLevel(invoke: Invoke) {
    val ret = JSObject()
    ret.put("level", if (recording) level.toDouble() else 0.0)
    invoke.resolve(ret)
  }

  @Command
  fun recordStop(invoke: Invoke) {
    onWorker(invoke, "录音停止失败") {
      recording = false
      level = 0f
      recThread?.join(1000)
      recorder?.run { stop(); release() }
      recorder = null
      val raw = synchronized(pcm) { pcm.toByteArray() }
      val shorts = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
      val out = ByteBuffer.allocate(shorts.remaining() * 4).order(ByteOrder.LITTLE_ENDIAN)
      val of = out.asFloatBuffer()
      while (shorts.hasRemaining()) of.put(shorts.get() / 32768f)
      val ret = JSObject()
      ret.put("audio", Base64.encodeToString(out.array(), Base64.NO_WRAP))
      ret.put("samples", raw.size / 2)
      invoke.resolve(ret)
    }
  }

  // ---- 系统 TTS：AI 回复、日记这类现编的句子（例句和单词走预生成的音频包）----
  private var tts: TextToSpeech? = null
  private var ttsReady: Boolean? = null
  private val ttsWaiting = mutableListOf<() -> Unit>()
  private val speaking = mutableMapOf<String, Invoke>()

  private fun withTts(invoke: Invoke, block: (TextToSpeech) -> Unit) {
    when (ttsReady) {
      true -> block(tts!!)
      false -> invoke.reject("手机上没有可用的语音引擎：到系统设置 → 文字转语音 里装一个（例如 Google 语音服务）")
      null -> {
        synchronized(ttsWaiting) { ttsWaiting.add { withTts(invoke, block) } }
        if (tts == null) {
          tts = TextToSpeech(activity) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
              override fun onStart(id: String) {}
              override fun onDone(id: String) { speaking.remove(id)?.resolve(JSObject()) }
              @Deprecated("旧接口") override fun onError(id: String) { speaking.remove(id)?.reject("朗读失败") }
              override fun onStop(id: String, interrupted: Boolean) { speaking.remove(id)?.resolve(JSObject()) }
            })
            val q = synchronized(ttsWaiting) { ttsWaiting.toList().also { ttsWaiting.clear() } }
            q.forEach { it() }
          }
        }
      }
    }
  }

  @Command
  fun speak(invoke: Invoke) {
    val args = invoke.parseArgs(SpeakArgs::class.java)
    withTts(invoke) { t ->
      val loc = Locale.forLanguageTag(args.lang)
      val ok = t.setLanguage(loc)
      if (ok == TextToSpeech.LANG_MISSING_DATA || ok == TextToSpeech.LANG_NOT_SUPPORTED) t.setLanguage(Locale.US)
      t.setSpeechRate(args.rate)
      val id = "u" + SystemClock.elapsedRealtimeNanos()
      speaking[id] = invoke
      if (t.speak(args.text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
        speaking.remove(id)
        invoke.reject("朗读失败")
      }
    }
  }

  @Command
  fun speakStop(invoke: Invoke) {
    tts?.stop()
    invoke.resolve(JSObject())
  }

  // ---- 听学：前台播放服务（见 Listen.kt）。锁屏、切到后台、关掉听学页都接着播 ----
  @Command
  fun listenStart(invoke: Invoke) {
    val a = invoke.parseArgs(ListenStartArgs::class.java)
    ListenService.with(activity) { s ->
      try {
        s.load(a.tracks, a.rate, a.repeat)
        invoke.resolve(JSObject())
      } catch (e: Throwable) {
        invoke.reject("没能开始播放：${e.javaClass.simpleName}: ${e.message}")
      }
    }
  }

  @Command
  fun listenControl(invoke: Invoke) {
    val a = invoke.parseArgs(ListenControlArgs::class.java)
    val s = ListenService.instance
    if (s == null) { invoke.resolve(JSObject()); return }
    activity.runOnUiThread {
      try { s.control(a.action, a.value) } catch (e: Throwable) { android.util.Log.w("SaydayListen", "控制失败 ${a.action}", e) }
      invoke.resolve(JSObject())
    }
  }

  @Command
  fun listenState(invoke: Invoke) {
    val s = ListenService.instance
    if (s == null) { invoke.resolve(JSObject().apply { put("status", "idle") }); return }
    activity.runOnUiThread {
      val r = JSObject()
      try {
        val o = s.state()
        for (k in o.keys()) r.put(k, o.get(k))
      } catch (e: Throwable) {
        r.put("status", "idle")
      }
      invoke.resolve(r)
    }
  }

  @Command
  fun listenDrain(invoke: Invoke) {
    val r = JSObject()
    r.put("heard", ListenService.drain(activity))
    invoke.resolve(r)
  }

  // ---- 应用内更新（见 Updater.kt）----
  private val updater by lazy { Updater(activity) }

  @Command
  fun updateStart(invoke: Invoke) {
    val a = invoke.parseArgs(UpdateArgs::class.java)
    updater.start(a.urls.toList(), a.sha256, a.size, a.version)
    invoke.resolve(updateState())
  }

  @Command
  fun updateStatus(invoke: Invoke) {
    invoke.resolve(updateState())
  }

  @Command
  fun updateInstall(invoke: Invoke) {
    activity.runOnUiThread {
      try {
        val ret = JSObject()
        ret.put("opened", updater.install())
        invoke.resolve(ret)
      } catch (e: Throwable) {
        invoke.reject(e.message ?: "无法打开安装器")
      }
    }
  }

  private fun updateState(): JSObject {
    val r = JSObject()
    r.put("current", updater.appVersion())
    r.put("state", updater.state)
    r.put("done", updater.done.toDouble())
    r.put("total", updater.total.toDouble())
    r.put("error", updater.error)
    return r
  }

  // ---- 桌面小组件：网页算好内容推过来，存起来并刷新所有种类（见 Widgets.kt） ----
  @Command
  fun updateWidget(invoke: Invoke) {
    val a = invoke.parseArgs(WidgetArgs::class.java)
    // 新版网页给 json；没有就用老字段拼一份最小的
    val json = a.json.ifEmpty {
      org.json.JSONObject().put("date", a.date).put("weekEnd", a.headUntil).put("head", a.head).put("practiced", a.practiced)
        .put("main", a.main).put("sub", a.sub)
        .put("words", org.json.JSONArray().apply { if (a.word.isNotEmpty()) put(org.json.JSONObject().put("w", a.word).put("zh", a.meaning)) })
        .toString()
    }
    activity.getSharedPreferences(Widgets.PREFS, android.content.Context.MODE_PRIVATE).edit().putString("json", json).apply()
    Widgets.renderAll(activity)
    invoke.resolve(JSObject())
  }

  // ---- 小组件按钮带的动作：打开 App 时取走（practice / episode / words） ----
  private var pendingAction: String? = activity.intent?.getStringExtra(Widgets.EXTRA_ACTION)?.also { activity.intent?.removeExtra(Widgets.EXTRA_ACTION) }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    intent.getStringExtra(Widgets.EXTRA_ACTION)?.let { pendingAction = it }
  }

  @Command
  fun takeAction(invoke: Invoke) {
    val ret = JSObject()
    ret.put("action", pendingAction ?: "")
    pendingAction = null
    invoke.resolve(ret)
  }

  // ---- 导出备份：WebView 不处理网页触发的下载，这里直接写进系统“下载”目录 ----
  @Command
  fun saveToDownloads(invoke: Invoke) {
    val args = invoke.parseArgs(SaveArgs::class.java)
    onWorker(invoke, "保存失败") {
      val bytes = Base64.decode(args.data, Base64.DEFAULT)
      val where: String
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = activity.contentResolver
        val dir = Environment.DIRECTORY_DOWNLOADS + "/Sayday"
        var uri: Uri? = null
        if (args.replace) {
          // 只查得到本 App 自己写的文件（不用存储权限）；RELATIVE_PATH 存的时候带结尾的斜杠
          resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH} IN (?, ?)",
            arrayOf(args.name, "$dir/", dir), null
          )?.use { c -> if (c.moveToFirst()) uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)) }
        }
        val target = uri ?: resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
          put(MediaStore.Downloads.DISPLAY_NAME, args.name)
          put(MediaStore.Downloads.MIME_TYPE, args.mime)
          put(MediaStore.Downloads.RELATIVE_PATH, dir)
        }) ?: throw IllegalStateException("无法创建文件")
        // "wt"：覆盖时先截断，不然新内容比旧的短，文件尾巴会留着旧内容
        resolver.openOutputStream(target, "wt")!!.use { it.write(bytes) }
        where = "下载/Sayday/" + args.name
      } else {
        // 安卓 9 及以下：写到 App 自己的外部目录（不用存储权限）
        val dir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: activity.filesDir
        File(dir, args.name).writeBytes(bytes)
        where = File(dir, args.name).absolutePath
      }
      val ret = JSObject()
      ret.put("path", where)
      invoke.resolve(ret)
    }
  }

  // ---- 支持日日说：收款码存进相册（微信扫一扫只能从相册选图）----
  @Command
  fun saveImage(invoke: Invoke) {
    val args = invoke.parseArgs(SaveArgs::class.java)
    onWorker(invoke, "保存失败") {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw IllegalStateException("这台手机的系统版本存不了图，请截图保存")
      val bytes = Base64.decode(args.data, Base64.DEFAULT)
      val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, args.name)
        put(MediaStore.Images.Media.MIME_TYPE, args.mime)
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Sayday")
      }
      val uri = activity.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IllegalStateException("无法创建图片")
      activity.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
      val ret = JSObject()
      ret.put("path", "相册/Pictures/Sayday/" + args.name)
      invoke.resolve(ret)
    }
  }

  /** 面对面同步：本机的局域网 IPv4 地址（Wi-Fi、自己开的热点），无线网卡排前面 */
  @Command
  fun lanAddrs(invoke: Invoke) {
    val out = mutableListOf<Pair<Int, String>>()
    try {
      for (ni in java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
        if (!ni.isUp || ni.isLoopback) continue
        val rank = when {
          ni.name.startsWith("wlan") || ni.name.startsWith("ap") || ni.name.startsWith("swlan") -> 0
          ni.name.startsWith("eth") || ni.name.startsWith("rndis") -> 1
          else -> 2
        }
        for (a in java.util.Collections.list(ni.inetAddresses)) {
          if (a is java.net.Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) out.add(rank to (a.hostAddress ?: continue))
        }
      }
    } catch (e: Exception) { /* 列不出来就交给 Rust 那边猜 */ }
    val ret = JSObject()
    ret.put("addrs", org.json.JSONArray(out.sortedBy { it.first }.map { it.second }.distinct()))
    invoke.resolve(ret)
  }

  /** 用别的 App 打开链接（weixin:// 这类 WebView 自己打不开）；没装对应 App 返回 ok=false */
  @Command
  fun openUrl(invoke: Invoke) {
    val args = invoke.parseArgs(UrlArgs::class.java)
    val ok = try {
      activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(args.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      true
    } catch (e: ActivityNotFoundException) {
      false
    } catch (e: SecurityException) {
      false
    }
    val ret = JSObject()
    ret.put("ok", ok)
    invoke.resolve(ret)
  }

  // ---- 设置页「提醒与小组件」 ----
  /** 桌面上放了几个小组件、能不能一键添加、通知开没开（系统层面的总开关） */
  @Command
  fun systemStatus(invoke: Invoke) {
    val mgr = AppWidgetManager.getInstance(activity)
    val ret = JSObject()
    val counts = Widgets.count(activity)
    ret.put("widgets", counts.values.sum())
    ret.put("kinds", JSObject().apply { for ((k, n) in counts) put(k, n) })
    ret.put("canPin", Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && mgr.isRequestPinAppWidgetSupported)
    ret.put("notify", NotificationManagerCompat.from(activity).areNotificationsEnabled())
    invoke.resolve(ret)
  }

  /** 请求把某种小组件放到桌面（系统弹确认框）；桌面不支持时 ok=false，网页那边提示手动添加 */
  @Command
  fun pinWidget(invoke: Invoke) {
    val a = invoke.parseArgs(PinArgs::class.java)
    val cls = Widgets.KINDS[a.kind] ?: SaydayWidget::class.java
    val mgr = AppWidgetManager.getInstance(activity)
    val ok = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && mgr.isRequestPinAppWidgetSupported &&
      mgr.requestPinAppWidget(ComponentName(activity, cls), null, null)
    val ret = JSObject()
    ret.put("ok", ok)
    invoke.resolve(ret)
  }

  /** 打开系统里本 App 的通知设置页（关了通知、想换提醒铃声时用） */
  @Command
  fun openNotifySettings(invoke: Invoke) {
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
      Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
    else
      Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + activity.packageName))
    activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    invoke.resolve(JSObject())
  }

  // ---- 通知里做题（见 Quiz.kt） ----
  /** 交一批题和接下来几天的出题时间；times 为空 = 关掉 */
  @Command
  fun quizSet(invoke: Invoke) {
    val a = invoke.parseArgs(QuizArgs::class.java)
    Quiz.store(activity, a.questions, a.times)
    invoke.resolve(JSObject())
  }

  /** 取走通知里答过的题 */
  @Command
  fun quizDrain(invoke: Invoke) {
    val ret = JSObject()
    ret.put("answers", Quiz.drain(activity))
    invoke.resolve(ret)
  }

  /** 设置页“现在试一题”：马上弹一轮 */
  @Command
  fun quizTest(invoke: Invoke) {
    Quiz.startRound(activity)
    invoke.resolve(JSObject())
  }
}
