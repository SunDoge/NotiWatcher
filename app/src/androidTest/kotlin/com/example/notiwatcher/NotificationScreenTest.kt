package com.example.notiwatcher

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class NotificationScreenTest {
  @get:Rule val compose = createAndroidComposeRule<MainActivity>()

  @Test
  fun allFourDestinationsHaveLargeTargetsAtTheBottom() {
    val window = compose.onRoot().getUnclippedBoundsInRoot()
    for (label in listOf("通知", "来源", "转发", "记录")) {
      val tab = compose.onNodeWithText(label).assertIsDisplayed().assertHasClickAction()
      val bounds = tab.getUnclippedBoundsInRoot()
      assertTrue(bounds.top > (window.top + window.bottom) / 2)
      assertTrue(bounds.right - bounds.left >= 48.dp && bounds.bottom - bounds.top >= 48.dp)
      tab.performClick().assertIsSelected()
    }
  }

  @Test
  fun addAndRemoveAnAppWithoutALauncherIcon() {
    val watcher = compose.activity.watcher
    val name = "org.example.notiwatcher.fixture"
    try {
      compose.onNodeWithText("来源").performClick()
      compose.onNode(hasSetTextAction()).performTextReplacement(name)
      compose.waitUntil(5_000) { compose.onAllNodes(hasText("添加到白名单")).fetchSemanticsNodes().isNotEmpty() }
      compose.onNodeWithText("添加到白名单").performClick()
      compose.waitUntil(5_000) { watcher.config.value.allows(name) }
      compose.onNodeWithText("只看已选", substring = true).performClick()
      compose.onNodeWithText("通知").performClick()
      compose.onNodeWithText("来源").performClick()
      compose.onNode(hasText(name) and isToggleable()).assertIsOn().performClick()
      compose.waitUntil(5_000) { !watcher.config.value.allows(name) }
    } finally {
      runBlocking { watcher.setSource(name, false).join() }
    }
  }

  @Test
  fun navigateToSourcesAndForwardingThenBack() {
    compose.onNodeWithText("最近通知").assertExists()
    compose.onNodeWithText("来源").performClick()
    compose.onNodeWithText("通知来源").assertExists()
    compose.onNodeWithText("转发").performClick()
    compose.onNodeWithText("转发目标").assertExists()
    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.onNodeWithText("最近通知").assertExists()
  }

  @Test
  fun samplePickerAndLogsAreReachableWithoutConfiguration() {
    compose.onNodeWithText("转发").performClick()
    compose.onNodeWithText("添加示例").performScrollTo().performClick()
    compose.onNodeWithText("Weverse").assertExists()
    compose.onNodeWithText("小红书订单").assertExists()
    compose.onNodeWithText("关闭").performClick()
    compose.onNodeWithText("记录").performClick()
    compose.onNodeWithText("转发记录").assertExists()
  }

  @Test
  fun invalidAirpostAddressFailsBeforeAnyRequest() {
    compose.onNodeWithText("转发").performClick()
    compose.onNodeWithText("Airpost").performClick()
    compose.onNodeWithText("Airpost HTTPS 地址").performTextReplacement("http://invalid.example")
    compose.onNodeWithText("保存配置").performScrollTo().performClick()
    compose.onNodeWithText("请输入有效的 HTTPS 地址").assertExists()
    compose.onNodeWithText("关闭").performClick()
  }

  @Test
  fun bundledExamplesRunInAndroidQuickJs() = runBlocking {
    for (example in ScriptExample.entries) {
      val js = compose.activity.assets.open(example.file).bufferedReader().use { it.readText() }
      val script = ForwardScript("sample", example.file, js)
      ForwardScripts.checkScript(script)
      val source = if (example == ScriptExample.WEVERSE) "co.benx.weverse" else "com.xingin.xhs"
      val event = ReceivedNotification("k", source, "消息", "有人下单 🎁", 100)
      val request = ForwardScripts.evaluate(script, event, "", mode = ForwardMode.AIRPOST)
      assertTrue(requireNotNull(request).body.contains(event.text))
    }
  }
}
