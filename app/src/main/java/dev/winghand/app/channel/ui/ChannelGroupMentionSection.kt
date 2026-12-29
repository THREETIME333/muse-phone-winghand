package dev.winghand.app.channel.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.winghand.app.R
import dev.winghand.app.channel.ChannelGroupPolicy
import dev.winghand.app.ui.components.DetailNote
import dev.winghand.app.ui.components.GroupCard
import dev.winghand.app.ui.components.GroupLabel
import dev.winghand.app.ui.components.ListRow
import dev.winghand.app.ui.components.WinghandDialog
import dev.winghand.app.ui.components.WinghandSwitch
import dev.winghand.app.ui.theme.WinghandIcons
import dev.winghand.app.ui.theme.WinghandTheme

/**
 * Shared 3-toggle Server & Group `@mention` section + platform setup guide for Telegram, Discord, and Slack.
 * All three toggles default to false (DMs only, owner only, chat-only for others).
 */
@Composable
internal fun ChannelGroupMentionSection(
    policy: ChannelGroupPolicy,
    onPolicyChange: (ChannelGroupPolicy) -> Unit,
    setupSteps: List<Pair<String, String>>,
    setupNote: String? = null,
    enabled: Boolean = true,
) {
    val c = WinghandTheme.colors
    var confirmPhoneTasks by remember { mutableStateOf(false) }

    GroupLabel(stringResource(R.string.channel_group_section_title))
    GroupCard {
        ListRow(
            icon = WinghandIcons.Chats,
            title = stringResource(R.string.channel_group_allow_title),
            first = true,
            onClick = if (enabled) ({
                val next = !policy.allowGroupMentions
                onPolicyChange(
                    if (next) policy.copy(allowGroupMentions = true)
                    else ChannelGroupPolicy(),
                )
            }) else null,
        ) {
            WinghandSwitch(
                checked = policy.allowGroupMentions,
                onCheckedChange = { next ->
                    onPolicyChange(
                        if (next) policy.copy(allowGroupMentions = true)
                        else ChannelGroupPolicy(),
                    )
                },
                enabled = enabled,
            )
        }

        if (policy.allowGroupMentions) {
            ListRow(
                icon = WinghandIcons.Person,
                title = stringResource(R.string.channel_group_anyone_title),
                subtitle = stringResource(R.string.channel_group_anyone_sub),
                onClick = if (enabled) ({
                    val next = !policy.allowAnyone
                    onPolicyChange(
                        policy.copy(
                            allowAnyone = next,
                            allowNonOwnerPhoneTasks = if (next) policy.allowNonOwnerPhoneTasks else false,
                        ),
                    )
                }) else null,
            ) {
                WinghandSwitch(
                    checked = policy.allowAnyone,
                    onCheckedChange = { next ->
                        onPolicyChange(
                            policy.copy(
                                allowAnyone = next,
                                allowNonOwnerPhoneTasks = if (next) policy.allowNonOwnerPhoneTasks else false,
                            ),
                        )
                    },
                    enabled = enabled,
                )
            }

            if (policy.allowAnyone) {
                ListRow(
                    icon = WinghandIcons.Phone,
                    title = stringResource(R.string.channel_group_phone_others_title),
                    onClick = if (enabled) ({
                        if (policy.allowNonOwnerPhoneTasks) {
                            onPolicyChange(policy.copy(allowNonOwnerPhoneTasks = false))
                        } else {
                            confirmPhoneTasks = true
                        }
                    }) else null,
                ) {
                    WinghandSwitch(
                        checked = policy.allowNonOwnerPhoneTasks,
                        onCheckedChange = { next ->
                            if (!next) {
                                onPolicyChange(policy.copy(allowNonOwnerPhoneTasks = false))
                            } else {
                                confirmPhoneTasks = true
                            }
                        },
                        enabled = enabled,
                    )
                }
            }
        }
    }

    if (policy.allowGroupMentions && setupSteps.isNotEmpty()) {
        GroupLabel(stringResource(R.string.channel_group_setup_title))
        GroupCard(note = setupNote) {
            setupSteps.forEachIndexed { index, (title, subtitle) ->
                ListRow(
                    icon = WinghandIcons.Info,
                    title = title,
                    subtitle = subtitle,
                    first = index == 0,
                )
            }
        }
    }

    if (confirmPhoneTasks) {
        WinghandDialog(
            onDismissRequest = { confirmPhoneTasks = false },
            title = { Text(stringResource(R.string.channel_group_phone_warn_title)) },
            text = { Text(stringResource(R.string.channel_group_phone_warn_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmPhoneTasks = false
                    onPolicyChange(policy.copy(allowNonOwnerPhoneTasks = true))
                }) {
                    Text(stringResource(R.string.channel_group_phone_warn_confirm), color = c.bad)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmPhoneTasks = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/**
 * 渠道页最下面的「详情」:隐私说明、私聊规则、支持的能力这类不影响怎么配的话收在这里,点开才看。
 * [capabilities] 是「能力 — 支持情况」,排成一段列表放在最后。
 */
@Composable
internal fun ChannelDetails(paragraphs: List<String>, capabilitiesTitle: String, capabilities: List<Pair<String, String>>) {
    val caps = capabilitiesTitle + "\n" + capabilities.joinToString("\n") { (name, state) -> "· $name — $state" }
    DetailNote("", (paragraphs + caps).joinToString("\n\n"), Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp))
}
