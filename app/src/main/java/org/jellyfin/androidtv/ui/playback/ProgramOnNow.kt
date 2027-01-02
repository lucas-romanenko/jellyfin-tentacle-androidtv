package org.jellyfin.androidtv.ui.playback

import org.jellyfin.sdk.model.api.BaseItemDto
import java.time.LocalDateTime

/** Whether a programme that ends at [end] is over at [now]; one without a known end is not. */
fun hasEnded(end: LocalDateTime?, now: LocalDateTime): Boolean = end != null && !end.isAfter(now)

/**
 * The programme Record acts on, from [channel] as the server has it now: null when the server has
 * none, or still gives one that is over (a gap in the guide), as booking that one records nothing.
 */
fun programToRecord(channel: BaseItemDto, now: LocalDateTime): BaseItemDto? =
	channel.currentProgram?.takeUnless { hasEnded(it.endDate, now) }
