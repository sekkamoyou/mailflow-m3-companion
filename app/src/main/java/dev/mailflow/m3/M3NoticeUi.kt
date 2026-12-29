package dev.mailflow.m3

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun M3NoticePrioritySection(
    controller: M3NoticePriorityController,
    actionsEnabled: Boolean = true,
    onEnableCategorization: () -> Unit = {},
    titleRequester: BringIntoViewRequester? = null
) {
    LaunchedEffect(controller) {
        if (!controller.isDemo) controller.load()
    }
    val status = controller.status
    val loading = controller.isLoading
    val saving = controller.isSaving
    val dirty = controller.hasChanges
    var selectedCategory by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth()) {
        Text(
            tr("분류별 중요도"),
            (titleRequester?.let { Modifier.bringIntoViewRequester(it) } ?: Modifier)
                .padding(horizontal = 20.dp, vertical = 4.dp),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            tr("Android에서는 중요도에 따라 알림 채널을 선택합니다. 소리와 진동은 기기 채널 설정을 따릅니다."),
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            tr("중요도는 알림 전송 신속성에 대한 요청이며 OS의 소리·팝업·무음 설정과는 다릅니다. 높음도 즉시 도착을 보장하지 않으며 낮음·매우 낮음은 지연될 수 있다는 뜻입니다."),
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            tr("여러 메일이 묶인 알림은 그중 가장 높은 우선순위를 사용합니다."),
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!controller.categorizationEnabled) {
            Text(
                tr("메일 자동 분류를 켜면 분류별로 알림 중요도를 적용할 수 있습니다."),
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(
                onClick = onEnableCategorization,
                modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp),
                enabled = actionsEnabled && !controller.isDemo
            ) {
                Text(tr("자동 분류 켜기"))
            }
        }
        when {
            loading -> Text(
                tr("불러오는 중…"),
                Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            status == M3NoticePriorityStatus.LOAD_ERROR -> Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    tr("푸시 우선순위를 불러오지 못했습니다. 다시 시도하세요."),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedButton(
                    onClick = { controller.load() },
                    modifier = Modifier.heightIn(min = 48.dp),
                    enabled = actionsEnabled
                ) {
                    Text(tr("다시 시도"))
                }
            }
            else -> {
                categories.forEach { (key, name) ->
                    val selected = controller.draft[key] ?: "high"
                    ListItem(
                        content = { Text(name) },
                        trailingContent = {
                            Box {
                                TextButton(
                                    onClick = { selectedCategory = key },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    enabled = !controller.isDemo && !saving
                                ) {
                                    Text(notificationPriorities.getValue(selected))
                                    Icon(Icons.Outlined.ArrowDropDown, null)
                                }
                                DropdownMenu(selectedCategory == key, { selectedCategory = null }) {
                                    notificationPriorities.forEach { (value, label) ->
                                        DropdownMenuItem(
                                            text = { Text(label) },
                                            trailingIcon = {
                                                if (selected == value) Icon(Icons.Outlined.Check, null)
                                            },
                                            onClick = {
                                                selectedCategory = null
                                                controller.select(key, value)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    )
                }
                if (status == M3NoticePriorityStatus.SAVE_ERROR) {
                    Text(
                        tr("저장하지 못했습니다. 변경 내용은 유지됩니다. 다시 시도하세요."),
                        Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = { controller.save() },
                        modifier = Modifier.heightIn(min = 48.dp),
                        enabled = dirty && !saving && !controller.isDemo && actionsEnabled
                    ) {
                        Text(
                            when (status) {
                                M3NoticePriorityStatus.SAVING -> tr("저장 중…")
                                M3NoticePriorityStatus.SAVE_ERROR -> tr("다시 시도")
                                else -> tr("저장")
                            }
                        )
                    }
                    if (status == M3NoticePriorityStatus.SAVED) {
                        Text(
                            tr("계정에 저장했습니다."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}
