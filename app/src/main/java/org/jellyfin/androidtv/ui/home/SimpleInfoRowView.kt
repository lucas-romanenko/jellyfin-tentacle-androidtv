package org.jellyfin.androidtv.ui.home

import android.content.Context
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.request.ImageRequest
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.data.repository.RatingIconProvider
import org.jellyfin.androidtv.ui.browsing.composable.inforow.titleScores
import org.jellyfin.androidtv.ui.composable.getResolutionName
import org.jellyfin.androidtv.util.TimeUtils
import org.jellyfin.androidtv.util.sdk.hasTentacleLabel
import org.jellyfin.androidtv.util.sdk.tentacleLabel
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Lightweight View-based info row that displays metadata without Compose overhead.
 * Updates are simple property assignments with no recomposition.
 */
class SimpleInfoRowView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
) : LinearLayout(context, attrs), KoinComponent {
	
	private val apiClient by inject<ApiClient>()
	private val items = mutableListOf<TextView>()
	private var currentItemId: String? = null
	
	init {
		orientation = HORIZONTAL
		gravity = Gravity.CENTER_VERTICAL
		
		// Pre-create a pool of TextViews for reuse (increased for more metadata + ratings)
		repeat(20) {
			val textView = TextView(context).apply {
				setTextColor(ContextCompat.getColor(context, android.R.color.white))
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
				typeface = Typeface.DEFAULT
				setShadowLayer(3f, 0f, 1f, ContextCompat.getColor(context, android.R.color.black))
				setPadding(0, 0, dpToPx(12), 0)
			}
			items.add(textView)
			addView(textView)
		}
	}
	
	fun setItem(item: BaseItemDto?) {
		items.forEach { 
			it.visibility = GONE
			it.text = ""
			it.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0)
		}
		
		if (item == null) {
			currentItemId = null
			return
		}
		
		currentItemId = item.id.toString()
		
		val metadataItems = mutableListOf<String>()
		
		val dateText = when {
			// "YouTube · <channel>" or "Recording · Fri 23 Oct" in place of the year (or nothing)
			item.hasTentacleLabel -> item.tentacleLabel
			item.type == BaseItemKind.SERIES -> item.productionYear?.toString()
			item.type == BaseItemKind.EPISODE -> item.premiereDate?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
			else -> item.productionYear?.toString()
				?: item.premiereDate?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
		}
		dateText?.let { metadataItems.add(it) }
		
		if (item.type == BaseItemKind.EPISODE) {
			val seasonNum = item.parentIndexNumber
			val episodeNum = item.indexNumber
			if (seasonNum != null && episodeNum != null) {
				metadataItems.add("S${seasonNum}E${episodeNum}")
			}
		}
		
		item.officialRating?.let { rating ->
			if (rating.isNotBlank()) {
				metadataItems.add(rating)
			}
		}
		
		if (item.type == BaseItemKind.MOVIE) {
			item.runTimeTicks?.let { ticks ->
				val runtimeMs = ticks / 10_000
				metadataItems.add(TimeUtils.formatRuntimeHoursMinutes(context, runtimeMs))
			}
		}
		
		val mediaSource = item.mediaSources?.firstOrNull()
		val videoStream = mediaSource?.mediaStreams?.firstOrNull { it.type == org.jellyfin.sdk.model.api.MediaStreamType.VIDEO }
		
		val hasSdhSubtitles = mediaSource?.mediaStreams?.any { 
			it.type == org.jellyfin.sdk.model.api.MediaStreamType.SUBTITLE && it.isHearingImpaired 
		} == true
		val hasCcSubtitles = mediaSource?.mediaStreams?.any { 
			it.type == org.jellyfin.sdk.model.api.MediaStreamType.SUBTITLE && !it.isHearingImpaired 
		} == true
		
		if (hasSdhSubtitles) metadataItems.add("SDH")
		if (hasCcSubtitles) metadataItems.add("CC")
		
		if (videoStream?.width != null && videoStream.height != null) {
			val resolution = getResolutionName(
				context = context,
				width = videoStream.width!!,
				height = videoStream.height!!,
				interlaced = videoStream.isInterlaced
			)
			metadataItems.add(resolution)
		}
		
		var index = 0
		if (metadataItems.isNotEmpty()) {
			setItemText(index++, metadataItems.joinToString(" • "))
		}
		
		// IMDb and Rotten Tomatoes only, straight from the item (no lookups)
		item.titleScores.forEach { score ->
			val icon = RatingIconProvider.getIcon(apiClient.baseUrl, score.source, score.percent)
			if (icon != null) setItemTextWithIcon(index++, score.value, icon)
			else setItemText(index++, "${score.label} ${score.value}")
		}
	}
	
	private fun setItemText(index: Int, text: String) {
		if (index < items.size) {
			items[index].apply {
				this.text = text
				visibility = VISIBLE
			}
		}
	}
	
	private fun setItemTextWithIcon(index: Int, text: String, icon: RatingIconProvider.RatingIcon) {
		if (index < items.size) {
			val textView = items[index]
			textView.text = text
			textView.visibility = VISIBLE

			when (icon) {
				is RatingIconProvider.RatingIcon.LocalDrawable -> {
					val drawable = ContextCompat.getDrawable(context, icon.resId)
					drawable?.setBounds(0, 0, dpToPx(16), dpToPx(16))
					textView.setCompoundDrawables(drawable, null, null, null)
					textView.compoundDrawablePadding = dpToPx(4)
				}
				is RatingIconProvider.RatingIcon.ServerUrl -> {
					val size = dpToPx(16)
					val itemId = currentItemId
					val imageLoader = SingletonImageLoader.get(context)
					val request = ImageRequest.Builder(context)
						.data(icon.url)
						.target(
							onSuccess = { image ->
								// A newer item may already use this TextView
								if (currentItemId != itemId) return@target
								val drawable = image.asDrawable(context.resources)
								drawable.setBounds(0, 0, size, size)
								textView.setCompoundDrawables(drawable, null, null, null)
								textView.compoundDrawablePadding = dpToPx(4)
							}
						)
						.build()
					imageLoader.enqueue(request)
				}
			}
		}
	}
	
	private fun dpToPx(dp: Int): Int {
		return (dp * context.resources.displayMetrics.density).toInt()
	}
}
