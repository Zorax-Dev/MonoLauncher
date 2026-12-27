package app.olauncher.helper

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.MenuRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.ImageViewCompat
import app.olauncher.data.Prefs
import app.olauncher.data.WadaTheme
import app.olauncher.databinding.DialogBaseBinding
import app.olauncher.reducers.MonoUi

/**
 * Shows a popup menu hanging off the end edge of this view.
 * [configure] can add or tweak items before the menu is shown.
 */
fun View.showPopupMenu(
    @MenuRes menuRes: Int = 0,
    configure: (Menu) -> Unit = {},
    onItemClick: (MenuItem) -> Unit,
): PopupMenu {
    val popup = PopupMenu(context, this, Gravity.END)
    if (menuRes != 0) popup.menuInflater.inflate(menuRes, popup.menu)
    configure(popup.menu)
    popup.setOnMenuItemClickListener { item ->
        onItemClick(item)
        true
    }
    popup.show()
    return popup
}

/**
 * App dialog: solid Wada matte-paper card with crisp hairline border,
 * high-contrast rich typography, hidden-status-bar respect, and Android 12+ blur.
 */
class OlDialog(context: Context) : AlertDialog(context) {

    private var blur: WindowBlur? = null

    fun showRespectingStatusBar() {
        val window = window
        if (window != null) {
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window.setDimAmount(0.58f)
        }
        if (window == null || Prefs(context).showStatusBar) {
            show()
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            show()
            window.hideStatusBar()
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        blur = window?.let { WindowBlur(it).apply { fadeIn() } }
    }

    override fun dismiss() {
        val blur = blur ?: return super.dismiss()
        this.blur = null
        blur.fadeOut { super.dismiss() }
    }
}

private fun Context.buildPaperDialog(
    title: CharSequence,
    action: CharSequence,
    message: CharSequence? = null,
    neutral: CharSequence? = null,
    eyebrow: CharSequence? = null,
    onNeutral: () -> Unit = {},
    onAction: () -> Unit = {},
    content: ((ViewGroup) -> View)? = null,
): OlDialog {
    val dialog = OlDialog(this)
    val t = WadaTheme.active(this)
    val paperBg = MonoUi.paperSurface(this)
    val bodyInk = ColorUtils.blendARGB(paperBg, t.fg, 0.92f)
    val d = resources.displayMetrics.density
    val dp = { v: Int -> (v * d).toInt() }
    val binding = DialogBaseBinding.inflate(LayoutInflater.from(dialog.context))

    // Style the inner card so the outer FrameLayout margin never collides with inner padding.
    binding.card.background = GradientDrawable().apply {
        cornerRadius = dp(24).toFloat()
        setColor(paperBg)
        setStroke(
            dp(1).coerceAtLeast(1),
            ColorUtils.setAlphaComponent(t.fg, if (t.isDark) 42 else 28),
        )
    }

    if (!eyebrow.isNullOrBlank()) {
        binding.tvEyebrow.text = eyebrow
        binding.tvEyebrow.setTextColor(t.fgMuted)
        binding.tvEyebrow.isVisible = true
    }
    binding.tvTitle.text = title
    binding.tvTitle.setTextColor(t.fg)
    ImageViewCompat.setImageTintList(
        binding.ivClose,
        ColorStateList.valueOf(ColorUtils.blendARGB(paperBg, t.fg, 0.72f)),
    )

    if (!message.isNullOrBlank()) {
        binding.tvMessage.text = MonoUi.formatRichCopy(this, message.toString())
        binding.tvMessage.setTextColor(bodyInk)
        binding.tvMessage.isVisible = true
    }
    if (!neutral.isNullOrBlank()) {
        binding.tvNeutral.text = neutral
        binding.tvNeutral.setTextColor(t.fg)
        binding.tvNeutral.background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor(ColorUtils.blendARGB(paperBg, t.fg, if (t.isDark) 0.11f else 0.07f))
        }
        binding.tvNeutral.isVisible = true
    }
    binding.tvAction.text = action
    binding.tvAction.setTextColor(paperBg)
    binding.tvAction.background = GradientDrawable().apply {
        cornerRadius = dp(24).toFloat()
        setColor(t.fg)
    }

    content?.let {
        binding.contentContainer.addView(it(binding.contentContainer))
        binding.contentContainer.isVisible = true
    }
    dialog.setView(binding.root)
    binding.ivClose.setOnClickListener { dialog.dismiss() }
    binding.tvNeutral.setOnClickListener {
        onNeutral()
        dialog.dismiss()
    }
    binding.tvAction.setOnClickListener {
        onAction()
        dialog.dismiss()
    }
    return dialog
}

fun Context.createDialog(
    @StringRes title: Int,
    @StringRes action: Int,
    @StringRes message: Int = 0,
    @StringRes neutral: Int = 0,
    @StringRes eyebrow: Int = 0,
    onNeutral: () -> Unit = {},
    onAction: () -> Unit = {},
    content: ((ViewGroup) -> View)? = null,
): OlDialog = buildPaperDialog(
    title = getString(title),
    action = getString(action),
    message = if (message != 0) getString(message) else null,
    neutral = if (neutral != 0) getString(neutral) else null,
    eyebrow = if (eyebrow != 0) getString(eyebrow) else null,
    onNeutral = onNeutral,
    onAction = onAction,
    content = content,
)

/** Minimal matte-paper info popup for category guides and inline help buttons. */
fun Context.createPaperInfoDialog(
    title: String,
    body: String,
    eyebrow: String = "Guide",
    action: String = "Got it",
): OlDialog = buildPaperDialog(
    title = title,
    action = action,
    message = body,
    eyebrow = eyebrow,
)

/** Title with a close icon, optional eyebrow, highlighted message, and primary pill action. */
fun Context.showMessageDialog(
    @StringRes title: Int,
    @StringRes message: Int,
    @StringRes action: Int,
    @StringRes eyebrow: Int = 0,
    onAction: () -> Unit,
): OlDialog {
    val dialog = createDialog(title, action, message = message, eyebrow = eyebrow, onAction = onAction)
    dialog.showRespectingStatusBar()
    return dialog
}
