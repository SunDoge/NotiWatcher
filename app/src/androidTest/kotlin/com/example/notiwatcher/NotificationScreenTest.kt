package com.example.notiwatcher

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Rule
import org.junit.Test

class NotificationScreenTest {
  @get:Rule val compose = createAndroidComposeRule<MainActivity>()

  @Test
  fun navigateToSourcesAndForwardingThenBack() {
    compose.onNodeWithText("最近通知").assertExists()
    compose.onNodeWithText("来源").performClick()
    compose.onNodeWithText("通知来源").assertExists()
    compose.onNodeWithText("转发").performClick()
    compose.onNodeWithText("Worker HTTPS 地址").assertExists()
    compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
    compose.onNodeWithText("最近通知").assertExists()
  }
}
