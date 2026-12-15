package com.musa.ai.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.musa.ai.ui.copy.SimpleArabicCopy
import com.musa.ai.ui.theme.MusaPalette

@Composable
fun MusaHomeOverlayHost(
    uiState: MusaHomeUiState,
    extras: MusaInteractiveExtrasState,
    onDismiss: () -> Unit,
    onSelectPlan: (String) -> Unit,
    onPickImageFromDevice: () -> Unit,
    onUseSavedImage: (String) -> Unit,
    onInsertLibraryItem: (String) -> Unit,
    onSaveCustomization: (displayName: String, instructions: String) -> Unit,
    onCreateProject: (name: String, instruction: String) -> Unit,
    onSelectProject: (String?) -> Unit
) {
    when (extras.activeOverlay) {
        HomeActiveOverlay.None -> Unit

        HomeActiveOverlay.Subscription -> SubscriptionPlansDialog(
            currentPlan = uiState.accountPlanLabel,
            onSelectPlan = onSelectPlan,
            onDismiss = onDismiss
        )

        HomeActiveOverlay.Images -> DrawerImagesDialog(
            images = extras.savedImages,
            onPickImageFromDevice = onPickImageFromDevice,
            onUseSavedImage = onUseSavedImage,
            onDismiss = onDismiss
        )

        HomeActiveOverlay.Library -> DrawerLibraryDialog(
            items = extras.libraryItems,
            onInsertItem = onInsertLibraryItem,
            onDismiss = onDismiss
        )

        HomeActiveOverlay.Customize -> DrawerCustomizeDialog(
            initialName = uiState.profileDisplayName,
            initialInstructions = extras.customInstructions,
            onSave = onSaveCustomization,
            onDismiss = onDismiss
        )

        HomeActiveOverlay.Projects -> DrawerProjectsDialog(
            projects = extras.projects,
            activeProjectId = extras.activeProjectId,
            onCreateProject = onCreateProject,
            onSelectProject = onSelectProject,
            onDismiss = onDismiss
        )
    }
}

@Composable
private fun SubscriptionPlansDialog(
    currentPlan: String,
    onSelectPlan: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val plans = listOf(
        SimpleArabicCopy.ACCOUNT_PLAN_FREE to "محادثة يومية، وضع الوكيل، والنماذج الأساسية.",
        "الباقة المتقدمة" to "غير مفعّلة بعد — اختيارها لن يغيّر باقتك ولن يخصم أي مبلغ."
    )

    OverlayCardDialog(
        title = SimpleArabicCopy.SETTINGS_SUBSCRIPTION_TITLE,
        subtitle = SimpleArabicCopy.SETTINGS_SUBSCRIPTION_SUBTITLE,
        tag = "musa-subscription-dialog",
        onDismiss = onDismiss
    ) {
        plans.forEachIndexed { index, (planTitle, description) ->
            val isSelected = planTitle == currentPlan
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onSelectPlan(planTitle) }
                    .testTag("musa-plan-option-$index"),
                shape = RoundedCornerShape(14.dp),
                color = if (isSelected) MusaPalette.AccentSoft else MusaPalette.GlassSurface,
                border = BorderStroke(
                    width = 0.75.dp,
                    color = if (isSelected) MusaPalette.Accent else MusaPalette.GlassBorder
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(planTitle, style = MaterialTheme.typography.titleSmall, color = MusaPalette.TextPrimary)
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(description, style = MaterialTheme.typography.bodySmall, color = MusaPalette.TextSecondary)
                    }
                    if (isSelected) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = SimpleArabicCopy.MODEL_SELECTED_BADGE,
                            style = MaterialTheme.typography.labelSmall,
                            color = MusaPalette.Accent
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerImagesDialog(
    images: List<SavedImageItem>,
    onPickImageFromDevice: () -> Unit,
    onUseSavedImage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    OverlayCardDialog(
        title = SimpleArabicCopy.DRAWER_ITEM_IMAGES,
        subtitle = "الصور التي أضفتها أو أرفقتها في محادثاتك.",
        tag = "musa-images-dialog",
        onDismiss = onDismiss
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onPickImageFromDevice)
                .testTag("musa-pick-image-btn"),
            shape = RoundedCornerShape(12.dp),
            color = MusaPalette.Accent
        ) {
            Text(
                text = "إضافة صورة من الهاتف",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }

        if (images.isEmpty()) {
            Text(
                text = "لا توجد صور محفوظة بعد.",
                style = MaterialTheme.typography.bodySmall,
                color = MusaPalette.TextSecondary,
                modifier = Modifier.testTag("musa-images-empty")
            )
        } else {
            LazyColumn(
                modifier = Modifier.heightIn(max = 220.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(images, key = { it.id }) { image ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onUseSavedImage(image.id) }
                            .testTag("musa-saved-image-${image.id}"),
                        shape = RoundedCornerShape(12.dp),
                        color = MusaPalette.GlassSurface,
                        border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = image.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MusaPalette.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "إرفاق",
                                style = MaterialTheme.typography.labelSmall,
                                color = MusaPalette.Accent
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerLibraryDialog(
    items: List<LibrarySavedItem>,
    onInsertItem: (String) -> Unit,
    onDismiss: () -> Unit
) {
    OverlayCardDialog(
        title = SimpleArabicCopy.DRAWER_ITEM_LIBRARY,
        subtitle = "الملخصات والنصوص المحفوظة للرجوع السريع.",
        tag = "musa-library-dialog",
        onDismiss = onDismiss
    ) {
        if (items.isEmpty()) {
            Text(
                text = "المكتبة فارغة حاليًا. ستُحفظ الردود والملخصات المهمة هنا تلقائيًا.",
                style = MaterialTheme.typography.bodySmall,
                color = MusaPalette.TextSecondary,
                modifier = Modifier.testTag("musa-library-empty")
            )
        } else {
            LazyColumn(
                modifier = Modifier.heightIn(max = 260.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(items, key = { it.id }) { item ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onInsertItem(item.id) }
                            .testTag("musa-library-item-${item.id}"),
                        shape = RoundedCornerShape(12.dp),
                        color = MusaPalette.GlassSurface,
                        border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = MusaPalette.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = item.content,
                                style = MaterialTheme.typography.bodySmall,
                                color = MusaPalette.TextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerCustomizeDialog(
    initialName: String,
    initialInstructions: String,
    onSave: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    var displayName by rememberSaveable(initialName) { mutableStateOf(initialName) }
    var instructions by rememberSaveable(initialInstructions) { mutableStateOf(initialInstructions) }

    OverlayCardDialog(
        title = SimpleArabicCopy.DRAWER_ITEM_CUSTOMIZE,
        subtitle = "حدّد كيف تفضّل أن يخاطبك موسى ويرتّب إجاباته.",
        tag = "musa-customize-dialog",
        onDismiss = onDismiss
    ) {
        OverlayTextInput(
            label = "الاسم الظاهر",
            value = displayName,
            onValueChange = { displayName = it },
            placeholder = "اكتب اسمك...",
            tag = "musa-customize-name-input"
        )
        OverlayTextInput(
            label = "تفضيلات الرد",
            value = instructions,
            onValueChange = { instructions = it },
            placeholder = "مثال: اختصر الإجابات في نقاط واضحة بالعربية...",
            tag = "musa-customize-instructions-input"
        )
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onSave(displayName, instructions) }
                .testTag("musa-customize-save-btn"),
            shape = RoundedCornerShape(12.dp),
            color = MusaPalette.Accent
        ) {
            Text(
                text = "حفظ التخصيص",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun DrawerProjectsDialog(
    projects: List<WorkspaceProject>,
    activeProjectId: String?,
    onCreateProject: (String, String) -> Unit,
    onSelectProject: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    var newProjectName by rememberSaveable { mutableStateOf("") }
    var newProjectInstruction by rememberSaveable { mutableStateOf("") }

    OverlayCardDialog(
        title = SimpleArabicCopy.DRAWER_ITEM_PROJECTS,
        subtitle = "اجمع محادثاتك المترابطة في مشروع واحد منظم.",
        tag = "musa-projects-dialog",
        onDismiss = onDismiss
    ) {
        LazyColumn(
            modifier = Modifier.heightIn(max = 180.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(projects, key = { it.id }) { project ->
                val isSelected = project.id == activeProjectId
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectProject(if (isSelected) null else project.id) }
                        .testTag("musa-project-item-${project.id}"),
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) MusaPalette.AccentSoft else MusaPalette.GlassSurface,
                    border = BorderStroke(
                        0.75.dp,
                        if (isSelected) MusaPalette.Accent else MusaPalette.GlassBorder
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(11.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(project.name, style = MaterialTheme.typography.titleSmall, color = MusaPalette.TextPrimary)
                            Text(
                                project.instruction,
                                style = MaterialTheme.typography.bodySmall,
                                color = MusaPalette.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isSelected) {
                            Text(
                                text = SimpleArabicCopy.MODEL_SELECTED_BADGE,
                                style = MaterialTheme.typography.labelSmall,
                                color = MusaPalette.Accent
                            )
                        }
                    }
                }
            }
        }

        OverlayTextInput(
            label = "مشروع جديد",
            value = newProjectName,
            onValueChange = { newProjectName = it },
            placeholder = "اسم المشروع...",
            tag = "musa-new-project-name-input"
        )
        OverlayTextInput(
            label = "وصف مختصر",
            value = newProjectInstruction,
            onValueChange = { newProjectInstruction = it },
            placeholder = "كيف يساعدك موسى داخل هذا المشروع؟",
            tag = "musa-new-project-desc-input"
        )
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = newProjectName.isNotBlank()) {
                    onCreateProject(newProjectName, newProjectInstruction)
                    newProjectName = ""
                    newProjectInstruction = ""
                }
                .testTag("musa-create-project-btn"),
            shape = RoundedCornerShape(12.dp),
            color = if (newProjectName.isNotBlank()) MusaPalette.Accent else MusaPalette.GlassSurface
        ) {
            Text(
                text = "إنشاء وتفعيل المشروع",
                style = MaterialTheme.typography.labelLarge,
                color = if (newProjectName.isNotBlank()) Color.White else MusaPalette.TextMuted,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun OverlayCardDialog(
    title: String,
    subtitle: String,
    tag: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(tag),
                shape = RoundedCornerShape(22.dp),
                color = MusaPalette.SurfaceElevated,
                border = BorderStroke(0.75.dp, MusaPalette.GlassBorder)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = MusaPalette.TextPrimary)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MusaPalette.TextSecondary)
                    content()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Text(
                            text = SimpleArabicCopy.CLOSE_LABEL,
                            style = MaterialTheme.typography.labelLarge,
                            color = MusaPalette.TextSecondary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onDismiss)
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("$tag-close")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OverlayTextInput(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    tag: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MusaPalette.TextSecondary)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MusaPalette.GlassSurface,
            border = BorderStroke(0.5.dp, MusaPalette.GlassBorder)
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = MaterialTheme.typography.bodySmall.copy(color = MusaPalette.TextPrimary),
                cursorBrush = SolidColor(MusaPalette.Accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag(tag),
                decorationBox = { inner ->
                    if (value.isEmpty()) {
                        Text(placeholder, style = MaterialTheme.typography.bodySmall, color = MusaPalette.TextMuted)
                    }
                    inner()
                }
            )
        }
    }
}