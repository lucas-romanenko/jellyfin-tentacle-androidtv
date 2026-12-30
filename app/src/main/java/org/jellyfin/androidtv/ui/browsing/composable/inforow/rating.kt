package org.jellyfin.androidtv.ui.browsing.composable.inforow

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.data.repository.RatingIconProvider
import org.jellyfin.androidtv.ui.base.Icon
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.compose.koinInject

@Composable
private fun RatingItemWithLogo(
	icon: RatingIconProvider.RatingIcon?,
	contentDescription: String,
	rating: String,
) {
	Row(
		horizontalArrangement = Arrangement.spacedBy(6.dp),
		verticalAlignment = Alignment.CenterVertically,
		modifier = Modifier
			.background(
				Color.White.copy(alpha = 0.1f),
				RoundedCornerShape(6.dp),
			)
			.padding(horizontal = 10.dp, vertical = 6.dp),
	) {
		if (icon != null) RatingIconImage(icon = icon, contentDescription = contentDescription, modifier = Modifier.size(22.dp))
		Column {
			Text(rating, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.W700)
			Text(contentDescription, color = Color.White.copy(alpha = 0.5f), fontSize = 11.sp)
		}
	}
}

@Composable
private fun RatingIconImage(
	icon: RatingIconProvider.RatingIcon,
	contentDescription: String,
	modifier: Modifier = Modifier,
	tint: Color? = null
) {
	when (icon) {
		is RatingIconProvider.RatingIcon.ServerUrl -> AsyncImage(
			model = icon.url,
			contentDescription = contentDescription,
			modifier = modifier,
		)
		is RatingIconProvider.RatingIcon.LocalDrawable -> {
			if (tint != null) {
				Icon(
					painter = painterResource(icon.resId),
					contentDescription = contentDescription,
					modifier = modifier,
					tint = tint
				)
			} else {
				Image(
					painter = painterResource(icon.resId),
					contentDescription = contentDescription,
					modifier = modifier,
				)
			}
		}
	}
}

/**
 * The title's IMDb and Rotten Tomatoes scores (see [titleScores]), each as a chip with its logo.
 */
@Composable
fun InfoRowMultipleRatings(item: BaseItemDto) {
	val scores = remember(item.id, item.type, item.communityRating, item.criticRating) { item.titleScores }
	if (scores.isEmpty()) return
	val baseUrl = koinInject<ApiClient>().baseUrl

	@OptIn(ExperimentalLayoutApi::class)
	FlowRow(
		horizontalArrangement = Arrangement.spacedBy(8.dp),
		verticalArrangement = Arrangement.spacedBy(8.dp),
	) {
		scores.forEach { score ->
			RatingItemWithLogo(
				icon = RatingIconProvider.getIcon(baseUrl, score.source, score.percent),
				contentDescription = score.label,
				rating = score.value,
			)
		}
	}
}

/**
 * A parental rating item in the [BaseItemInfoRow].
 */
@Composable
fun InfoRowParentalRating(parentalRating: String) {
	InfoRowItem(
		contentDescription = stringResource(R.string.lbl_rating),
		colors = InfoRowColors.Default,
	) {
		Text(parentalRating, color = Color.White)
	}
}

/**
 * Compact inline ratings for the library browse HUD: the title's IMDb and Rotten Tomatoes scores
 * (see [titleScores]) as a small logo + value, no labels or background chips.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InfoRowCompactRatings(item: BaseItemDto, leadingContent: @Composable () -> Unit = {}) {
	val scores = remember(item.id, item.type, item.communityRating, item.criticRating) { item.titleScores }
	if (scores.isEmpty()) return
	val baseUrl = koinInject<ApiClient>().baseUrl

	Row(verticalAlignment = Alignment.CenterVertically) {
		leadingContent() // add a separator if adding content
		FlowRow(
			horizontalArrangement = Arrangement.spacedBy(6.dp),
			verticalArrangement = Arrangement.spacedBy(2.dp),
		) {
			scores.forEach { score -> CompactRatingChip(score, baseUrl) }
		}
	}
}

@Composable
private fun CompactRatingChip(score: TitleScore, baseUrl: String?) {
	val icon = RatingIconProvider.getIcon(baseUrl, score.source, score.percent)
	Row(
		horizontalArrangement = Arrangement.spacedBy(3.dp),
		verticalAlignment = Alignment.CenterVertically,
	) {
		if (icon != null) RatingIconImage(icon = icon, contentDescription = score.label, modifier = Modifier.size(16.dp))
		else Text(score.label, color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp, fontWeight = FontWeight.W700)
		Text(score.value, color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp, fontWeight = FontWeight.W700)
	}
}
