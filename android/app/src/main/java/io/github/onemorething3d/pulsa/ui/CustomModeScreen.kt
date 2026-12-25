package io.github.onemorething3d.pulsa.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.onemorething3d.pulsa.UiState

/** Add or edit a custom mode (Vendict: humidyPulsa/[deviceId]/customMode/[modeId]). */
@Composable
fun CustomModeScreen(s: UiState, a: Actions, id: Long?, close: () -> Unit) {
    val existing = remember(id) { s.customModes.firstOrNull { it.id == id } }
    val isNew = existing == null
    val initial: Map<String, Any> = remember(id) {
        existing?.params ?: (DEFAULT_PRESET_PARAMS + PRESET_FIELDS.mapNotNull { k -> s.params[k]?.let { k to it } })
    }
    var params by remember(id) { mutableStateOf(initial) }
    var name by remember(id) { mutableStateOf(existing?.name ?: "") }
    var done by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    // Editing the mode that is on the device right now: changes go straight to the humidifier.
    val live = !isNew && s.connected && s.str("Mist Preset") == "App Preset" && s.appliedModeId == id

    fun patch(values: Map<String, Any>) {
        params = params + values
        if (live) a.sendLive(values)
    }
    fun cancel() {
        if (live && !done) {
            val changed = initial.filter { (k, v) -> params[k] != v }
            if (changed.isNotEmpty()) a.sendLive(changed)
        }
        close()
    }
    fun save() {
        val n = name.trim()
        when {
            n.isEmpty() -> a.toast("이름을 입력해 주세요.")
            n.codePointCount(0, n.length) > CUSTOM_MODE_NAME_MAX -> a.toast("이름은 ${CUSTOM_MODE_NAME_MAX}자까지 입력할 수 있습니다.")
            else -> { done = true; a.saveMode(id, n, params); a.toast("저장했습니다."); close() }
        }
    }
    BackHandler { cancel() }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Header(if (isNew) "커스텀 모드 추가" else "커스텀 모드 편집", onBack = ::cancel)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).wrapContentWidth().widthIn(max = 640.dp).padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(gap = 8.dp) {
                SubLabel("이름")
                BasicTextField(
                    name, { if (it.codePointCount(0, it.length) <= CUSTOM_MODE_NAME_MAX) name = it },
                    singleLine = true, textStyle = T.body, cursorBrush = SolidColor(C.text),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    decorationBox = { inner ->
                        Box(
                            Modifier.fillMaxWidth().height(48.dp).border(1.dp, C.line, R4).padding(horizontal = 14.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (name.isEmpty()) Text("최대 ${CUSTOM_MODE_NAME_MAX}자", style = T.body, color = C.muted)
                            inner()
                        }
                    },
                )
                Text(
                    "${name.codePointCount(0, name.length)}/$CUSTOM_MODE_NAME_MAX", style = T.hint,
                    modifier = Modifier.align(Alignment.End),
                )
            }
            Card(gap = 16.dp) {
                Hint(
                    if (live) "이 모드가 기기에 적용 중이라 바꾸는 값이 바로 반영됩니다. 저장하지 않고 나가면 원래대로 돌아갑니다."
                    else "저장한 뒤 목록에서 모드를 누르면 기기에 적용됩니다.",
                )
                MistFields(get = { params[it] }, set = { k, v -> patch(mapOf(k to v)) })
                Divider()
                LightFields(get = { params[it] }, set = { k, v -> patch(mapOf(k to v)) }, setMany = ::patch)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("취소", Modifier.weight(1f), Kind.Outlined, onClick = ::cancel)
                BigButton("저장", Modifier.weight(1f), onClick = ::save)
            }
            if (!isNew) BigButton("이 모드 삭제", Modifier.fillMaxWidth(), Kind.Danger) { confirmDelete = true }
        }
    }
    if (confirmDelete && existing != null) ConfirmPopup(
        "커스텀 모드 삭제", "\"${existing.name}\" 모드를 삭제할까요?", "삭제", danger = true,
        onDismiss = { confirmDelete = false },
    ) { confirmDelete = false; done = true; a.deleteMode(existing.id); close() }
}
