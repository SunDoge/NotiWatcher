package com.example.notiwatcher

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.serialization.json.Json

internal data class ForwardConfig(
  val endpoint: String = "",
  val mode: ForwardMode = ForwardMode.WORKER,
  val hasSecret: Boolean = false,
  val scripts: List<ForwardScript> = emptyList(),
  val restrictSources: Boolean = false,
  val sources: Set<String> = emptySet(),
  val saveHistory: Boolean = false,
) {
  val canDispatch: Boolean
    get() = endpoint.isNotEmpty() && (mode != ForwardMode.AIRPOST || hasSecret)

  val destinationHash: String
    get() = ForwardScripts.sha256(if (mode == ForwardMode.AIRPOST) "airpost|$endpoint" else endpoint)

  fun allows(packageName: String) = !restrictSources || packageName in sources

  fun validateDestination(input: String, secret: String, target: ForwardMode, clearSecret: Boolean = false): String {
    if (target == ForwardMode.WORKER) return if (input.isEmpty()) "" else endpointUri(input).toString()
    if (input.isEmpty()) {
      require(secret.isEmpty()) { "请填写 Airpost HTTPS 地址" }
      return ""
    }
    val address = Airpost.endpoint(input)
    if (!clearSecret) {
      if (secret.isNotBlank()) Airpost.validateToken(secret.trim())
      else require(mode == target && endpoint == address && hasSecret) {
        "请为该 Airpost 地址和主题输入推送 Token"
      }
    }
    return address
  }
}

/** Accessed by the application's serialized I/O dispatcher. */
internal class ForwardPreferences(private val prefs: SharedPreferences) {
  private val airpost get() = prefs.getBoolean("airpost", false)

  fun read() = ForwardConfig(
    mode = if (airpost) ForwardMode.AIRPOST else ForwardMode.WORKER,
    endpoint = prefs.getString("endpoint", "").orEmpty(),
    hasSecret = if (airpost) prefs.contains(TOKEN)
    else prefs.contains(WRAPPED_SECRET) || !prefs.getString("secret", "").isNullOrEmpty(),
    scripts = Json.decodeFromString(prefs.getString("scripts", null) ?: "[]"),
    restrictSources = prefs.getBoolean("restrictSources", false),
    sources = prefs.getStringSet("sources", null).orEmpty().toSet(),
    saveHistory = prefs.getBoolean("saveHistory", false),
  )

  fun migrateSecret() {
    val legacy = prefs.getString("secret", null) ?: return
    val editor = prefs.edit()
    if (!prefs.contains(WRAPPED_SECRET) && legacy.isNotEmpty()) editor.wrap(legacy)
    editor.remove("secret").save()
  }

  fun secret(config: ForwardConfig = read()): String {
    val isAirpost = config.mode == ForwardMode.AIRPOST
    val encoded = prefs.getString(if (isAirpost) TOKEN else WRAPPED_SECRET, null) ?: return ""
    val purpose = if (isAirpost) config.destinationHash else WRAPPED_SECRET
    return LocalCipher.decrypt(Base64.decode(encoded, Base64.NO_WRAP), purpose)
  }

  fun configure(
    endpoint: String,
    secret: String,
    clearSecret: Boolean = false,
    mode: ForwardMode = ForwardMode.WORKER,
  ) {
    val old = read()
    val useAirpost = mode == ForwardMode.AIRPOST
    val address = old.validateDestination(endpoint, secret, mode, clearSecret)
    val editor = prefs.edit()
      .putString("endpoint", address)
      .putBoolean("airpost", useAirpost)
    if (useAirpost) {
      val hash = ForwardConfig(endpoint = address, mode = mode).destinationHash
      when {
        clearSecret || address.isEmpty() -> editor.remove(TOKEN)
        secret.isNotBlank() -> {
          editor.putString(TOKEN, Base64.encodeToString(LocalCipher.encrypt(secret.trim(), hash), Base64.NO_WRAP))
        }
      }
    } else {
      editor.remove(TOKEN)
      when {
        clearSecret -> editor.remove(WRAPPED_SECRET).remove("secret")
        secret.isNotEmpty() -> editor.wrap(secret).remove("secret")
      }
    }
    if (old.mode != mode) {
      editor.putString("scripts", Json.encodeToString(old.scripts.map { it.copy(enabled = false) }))
    }
    editor.save()
  }

  private fun SharedPreferences.Editor.wrap(secret: String) =
    putString(WRAPPED_SECRET, Base64.encodeToString(LocalCipher.encrypt(secret, WRAPPED_SECRET), Base64.NO_WRAP))

  fun scripts(value: List<ForwardScript>) =
    prefs.edit().putString("scripts", Json.encodeToString(value)).save()

  fun sources(restrict: Boolean, packages: Set<String>) =
    prefs.edit().putBoolean("restrictSources", restrict).putStringSet("sources", packages.toSet()).save()

  fun history(enabled: Boolean) = prefs.edit().putBoolean("saveHistory", enabled).save()

  private fun SharedPreferences.Editor.save() {
    check(commit()) { "无法保存转发配置，请检查存储空间。" }
  }

  private companion object {
    const val TOKEN = "airpost-token-v1"
    const val WRAPPED_SECRET = "signing-key-v1"
  }
}

internal fun readScript(context: Context, uri: Uri): ForwardScript {
  val resolver = context.contentResolver
  val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
    if (it.moveToFirst()) it.getString(0)?.take(128) else null
  } ?: "forward.js"
  val source = requireNotNull(resolver.openInputStream(uri)) { "无法读取脚本" }.use { stream ->
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
      val count = stream.read(buffer)
      if (count == -1) break
      require(output.size() + count <= 128 * 1024) { "脚本不能超过 128 KB" }
      output.write(buffer, 0, count)
    }
    output.toByteArray().decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
  }
  require(source.isNotBlank()) { "脚本为空" }
  return ForwardScript(UUID.randomUUID().toString(), name, source)
}
