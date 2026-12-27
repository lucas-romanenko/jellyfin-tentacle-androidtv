package org.jellyfin.androidtv.ui

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.KeyEvent
import android.widget.HorizontalScrollView
import org.jellyfin.androidtv.ui.livetv.guideFocusScrollDelta

class ObservableHorizontalScrollView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
	defStyleAttr: Int = android.R.attr.horizontalScrollViewStyle,
	defStyleRes: Int = 0,
) : HorizontalScrollView(context, attrs, defStyleAttr, defStyleRes) {
	var scrollViewListener: HorizontalScrollViewListener? = null

	/**
	 * The share of the width a child focused from another row must already show to leave the
	 * scroll where it is (the guide: [guideFocusScrollDelta]); 0, Android's own rule (its start
	 * comes on screen). Left / Right along a row always scroll as Android does.
	 */
	var keepFocusedVisibleShare: Float = 0f

	/** Up (false) or Down (true) is pressed, before the focus moves to another row. */
	var beforeRowChange: ((down: Boolean) -> Unit)? = null

	override fun dispatchKeyEvent(event: KeyEvent): Boolean {
		if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
			KeyEvent.KEYCODE_DPAD_UP -> beforeRowChange?.invoke(false)
			KeyEvent.KEYCODE_DPAD_DOWN -> beforeRowChange?.invoke(true)
		}
		return super.dispatchKeyEvent(event)
	}

	// Inside arrowScroll: the focus moves along the row (Left / Right).
	private var arrowing = false

	override fun arrowScroll(direction: Int): Boolean {
		arrowing = true
		try {
			return super.arrowScroll(direction)
		} finally {
			arrowing = false
		}
	}

	override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int {
		val stock = super.computeScrollDeltaToGetChildRectOnScreen(rect)
		if (arrowing || keepFocusedVisibleShare <= 0f || childCount == 0 || width == 0) return stock
		val fade = horizontalFadingEdgeLength
		// The visible span as Android's rule counts it (its fading edges excluded).
		val screenLeft = scrollX + if (rect.left > 0) fade else 0
		val screenRight = scrollX + width - if (rect.right < getChildAt(0).width) fade else 0
		return guideFocusScrollDelta(stock, rect.left, rect.right, screenLeft, screenRight, (width * keepFocusedVisibleShare).toInt())
	}

	override fun onScrollChanged(x: Int, y: Int, oldx: Int, oldy: Int) {
		super.onScrollChanged(x, y, oldx, oldy)
		scrollViewListener?.onScrollChanged(this, x, y, oldx, oldy)
	}
}
