package org.jellyfin.androidtv.ui.livetv;

import android.content.Context;
import android.graphics.Typeface;
import android.text.format.DateUtils;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.leanback.widget.HeaderItem;
import androidx.leanback.widget.ListRow;
import androidx.leanback.widget.Presenter;
import androidx.leanback.widget.Row;

import org.jellyfin.androidtv.R;
import org.jellyfin.androidtv.preference.SystemPreferences;
import org.jellyfin.androidtv.ui.ProgramGridCell;
import org.jellyfin.androidtv.ui.itemhandling.ItemRowAdapter;
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter;
import org.jellyfin.androidtv.util.DateTimeExtensionsKt;
import org.jellyfin.androidtv.util.TimeUtils;
import org.jellyfin.androidtv.util.Utils;
import org.jellyfin.androidtv.util.apiclient.EmptyResponse;
import org.jellyfin.sdk.model.api.BaseItemDto;
import org.koin.java.KoinJavaComponent;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import timber.log.Timber;

public class TvManager {
    private static List<BaseItemDto> allChannels;
    // Whose channels allChannels holds: the guide shows them at once on the next open, for them only
    private static UUID allChannelsUserId;
    // The guide's Favorites view: only this person's favourite channels (loaded on their own, fast)
    private static List<BaseItemDto> favoriteChannels;
    private static UUID[] channelIds;
    private static HashMap<UUID, ArrayList<BaseItemDto>> mProgramsDict = new HashMap<>();
    private static LocalDateTime needLoadTime;
    private static boolean forceReload;

    public static UUID getLastLiveTvChannel() {
        return Utils.uuidOrNull(KoinJavaComponent.<SystemPreferences>get(SystemPreferences.class).get(SystemPreferences.Companion.getLiveTvLastChannel()));
    }

    public static void setLastLiveTvChannel(UUID id) {
        SystemPreferences systemPreferences = KoinJavaComponent.<SystemPreferences>get(SystemPreferences.class);
        // Opened again (a retry after an error): the channel before it stays the previous one
        String last = systemPreferences.get(SystemPreferences.Companion.getLiveTvLastChannel());
        if (!id.toString().equals(last)) systemPreferences.set(SystemPreferences.Companion.getLiveTvPrevChannel(), last);
        systemPreferences.set(SystemPreferences.Companion.getLiveTvLastChannel(), id.toString());
        updateLastPlayedDate(id);
        // The player's recent channels know it before the server has the start report
        RecentChannelsStore.notePlayed(id, LocalDateTime.now());
        fillChannelIds();
    }

    public static UUID getPrevLiveTvChannel() {
        return Utils.uuidOrNull(KoinJavaComponent.<SystemPreferences>get(SystemPreferences.class).get(SystemPreferences.Companion.getLiveTvPrevChannel()));
    }

    public static List<BaseItemDto> getAllChannels() {
        return allChannels;
    }

    /** The stored list of every channel when it is the signed-in person's (the guide shows it at once), else null. */
    @Nullable
    public static List<BaseItemDto> getCachedAllChannels() {
        UUID user = TvManagerHelperKt.currentLiveTvUserId();
        if (allChannels != null && (user == null || !user.equals(allChannelsUserId))) {
            // Someone else's channels (another person signed in since): never shown, read anew
            allChannels = null;
            channelIds = null;
        }
        return allChannels;
    }

    /** Index of the last channel watched in [channels], 0 when it isn't there. */
    public static int lastChannelIndex(List<BaseItemDto> channels) {
        UUID last = getLastLiveTvChannel();
        for (int i = 0; i < channels.size(); i++) {
            if (channels.get(i).getId().equals(last)) return i;
        }
        return 0;
    }

    public static void forceReload() {
        forceReload = true;
    }

    public static boolean shouldForceReload() { return forceReload; }

    public static int getAllChannelsIndex(UUID id) {
        if (allChannels == null) return -1;
        for (int i = 0; i < allChannels.size(); i++) {
            if (allChannels.get(i).getId().equals(id)) return i;
        }
        return -1;
    }

    public static BaseItemDto getChannel(int ndx) {
        return allChannels.get(ndx);
    }

    public static void updateLastPlayedDate(UUID channelId) {
        if (allChannels != null) {
            int ndx = getAllChannelsIndex(channelId);
            if (ndx >= 0) {
                allChannels.set(ndx, TvManagerHelperKt.copyWithLastPlayedDate(allChannels.get(ndx), LocalDateTime.now()));
            }
        }
    }

    /** Replaces the stored copy of a channel, e.g. after its favourite changed. */
    public static void updateChannel(BaseItemDto channel) {
        int ndx = getAllChannelsIndex(channel.getId());
        if (ndx >= 0) allChannels.set(ndx, channel);
        if (favoriteChannels != null) {
            for (int i = 0; i < favoriteChannels.size(); i++) {
                if (favoriteChannels.get(i).getId().equals(channel.getId())) favoriteChannels.set(i, channel);
            }
        }
    }

    /** The stored copy of a channel (every channel, else the favourites), or null. */
    @Nullable
    public static BaseItemDto findChannel(UUID id) {
        int ndx = getAllChannelsIndex(id);
        if (ndx >= 0) return allChannels.get(ndx);
        if (favoriteChannels != null) {
            for (BaseItemDto channel : favoriteChannels) {
                if (channel.getId().equals(id)) return channel;
            }
        }
        return null;
    }

    /**
     * The guide's list changed live (GuideLiveUpdates): the stored copy follows, and the guide shows
     * the stored list, so later changes (a star from the guide) reach both. Returns it.
     */
    public static List<BaseItemDto> setLiveChannels(boolean favorites, List<BaseItemDto> channels) {
        if (favorites) {
            favoriteChannels = new ArrayList<>(channels);
            return favoriteChannels;
        }
        allChannels = new ArrayList<>(channels);
        allChannelsUserId = TvManagerHelperKt.currentLiveTvUserId();
        fillChannelIds();
        return allChannels;
    }

    /** Programmes of channels that just came into the guide; the other channels' programmes stay. */
    public static void addPrograms(Collection<BaseItemDto> programs, Collection<UUID> channelIds, LocalDateTime startTime) {
        for (UUID id : channelIds) mProgramsDict.put(id, new ArrayList<>());
        for (BaseItemDto program : programs) {
            UUID id = program.getChannelId();
            if (id == null || !mProgramsDict.containsKey(id)) continue;
            if (program.getEndDate() != null && program.getEndDate().isAfter(startTime))
                mProgramsDict.get(id).add(program);
        }
    }

    public static List<BaseItemDto> getFavoriteChannels() {
        return favoriteChannels;
    }

    /** Loads this person's favourite channels; the callback gets them (null = failed) and the count of all channels (null = unknown). */
    public static void loadFavoriteChannels(Fragment fragment, kotlin.jvm.functions.Function2<List<BaseItemDto>, Integer, kotlin.Unit> outerResponse) {
        TvManagerHelperKt.loadFavoriteLiveTvChannels(fragment, (channels, allCount) -> {
            if (channels != null) favoriteChannels = new ArrayList<>(channels);
            outerResponse.invoke(channels != null ? favoriteChannels : null, allCount);
            return kotlin.Unit.INSTANCE;
        });
    }

    public static void loadAllChannels(Fragment fragment, Function<Integer, Void> outerResponse) {
        TvManagerHelperKt.loadLiveTvChannels(fragment, channels -> {
            if (channels != null) {
                allChannels = new ArrayList<>(channels);
                allChannelsUserId = TvManagerHelperKt.currentLiveTvUserId();
                outerResponse.apply(fillChannelIds());
            } else {
                // -1: the channels could not be loaded (allChannels keeps what it had, maybe null)
                outerResponse.apply(-1);
            }
            return null;
        });
    }

    private static int fillChannelIds() {
        int ndx = 0;
        if (allChannels != null) {
            channelIds = new UUID[allChannels.size()];
            UUID last = getLastLiveTvChannel();
            int i = 0;
            for (BaseItemDto channel : allChannels) {
                channelIds[i++] = channel.getId();
                if (channel.getId().equals(last)) ndx = i;
            }
        }

        return ndx;
    }

    public static void getProgramsAsync(Fragment fragment, int startNdx, int endNdx, final LocalDateTime startTime, LocalDateTime endTime, final EmptyResponse outerResponse) {
        endNdx = endNdx > channelIds.length ? channelIds.length : endNdx+1; //array copy range final ndx is exclusive

        getProgramsAsync(fragment, Arrays.copyOfRange(channelIds, startNdx, endNdx), startTime, endTime, outerResponse);
    }

    /** Programmes of the channels [ids] (the guide's current page of its own channel list). */
    public static void getProgramsAsync(Fragment fragment, UUID[] ids, final LocalDateTime startTime, LocalDateTime endTime, final EmptyResponse outerResponse) {
        LocalDateTime startTimeRounded = startTime.withMinute(startTime.getMinute() >= 30 ? 30 : 0).withSecond(0).withNano(0);
        LocalDateTime endTimeRounded = endTime.minusSeconds(1);

        TvManagerHelperKt.getPrograms(fragment, ids, startTimeRounded, endTimeRounded, programs -> {
            if (programs != null) {
                Timber.d("*** About to build dictionary");
                buildProgramsDict(programs, startTime);
                Timber.d("*** Programs retrieval finished");

                outerResponse.onResponse();
            } else {
                outerResponse.onResponse();
            }

            return null;
        });

        Timber.d("*** About to get programs");
    }

    private static void buildProgramsDict(Collection<BaseItemDto> programs, LocalDateTime startTime) {
        mProgramsDict = new HashMap<>();
        for (BaseItemDto program : programs) {
            UUID id = program.getChannelId();
            if (!mProgramsDict.containsKey(id)) mProgramsDict.put(id, new ArrayList<BaseItemDto>());
            if (program.getEndDate().isAfter(startTime))
                mProgramsDict.get(id).add(program);
        }
        needLoadTime = startTime.plusMinutes(29);
    }

    public static List<BaseItemDto> getProgramsForChannel(UUID channelId, GuideFilters filters) {
        if (!mProgramsDict.containsKey(channelId)) return new ArrayList<>();

        List<BaseItemDto> results = mProgramsDict.get(channelId);
        boolean passes = filters == null || !filters.any();
        if (passes) return results;

        // There are filters - check them
        for (BaseItemDto program : results) {
            passes |= filters.passesFilter(program);
        }

        return passes ? results : new ArrayList<BaseItemDto>();
    }

    public static List<BaseItemDto> getProgramsForChannel(UUID channelId) {
        return !mProgramsDict.containsKey(channelId) ? new ArrayList<BaseItemDto>() : mProgramsDict.get(channelId);
    }

    public static void setTimelineRow(Context context, LinearLayout timelineRow, BaseItemDto program) {
        timelineRow.removeAllViews();
        LocalDateTime local = program.getStartDate();
        TextView on = new TextView(context);
        on.setText(context.getResources().getString(R.string.lbl_on));
        timelineRow.addView(on);
        TextView channel = new TextView(context);
        channel.setText(program.getChannelName());
        channel.setTypeface(null, Typeface.BOLD);
        channel.setTextColor(context.getResources().getColor(android.R.color.holo_blue_light));
        timelineRow.addView(channel);
        TextView datetime = new TextView(context);
        datetime.setText(new StringBuilder()
                .append(TimeUtils.getFriendlyDate(context, local))
                .append(" @ ")
                .append(DateTimeExtensionsKt.getTimeFormatter(context).format(local))
                .append(" (")
                .append(DateUtils.getRelativeTimeSpanString(local.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), Instant.now().toEpochMilli(), 0))
                .append(")")
        );
        timelineRow.addView(datetime);
    }

    // this makes focus movements more predictable for the grid view
    public static void setFocusParams(LinearLayout currentRow, LinearLayout otherRow, boolean up) {
        for (int currentRowNdx = 0; currentRowNdx < currentRow.getChildCount(); currentRowNdx++) {
            ProgramGridCell cell = (ProgramGridCell) currentRow.getChildAt(currentRowNdx);
            ProgramGridCell otherCell = getOtherCell(otherRow, cell);
            if (otherCell != null) {
                if (up) {
                    cell.setNextFocusUpId(otherCell.getId());
                } else {
                    cell.setNextFocusDownId(otherCell.getId());
                }
            }
        }
    }

    private static ProgramGridCell getOtherCell(LinearLayout otherRow, ProgramGridCell cell) {
        LocalDateTime start = cell.getProgram().getStartDate();
        return start != null ? getCellAt(otherRow, start) : null;
    }

    /** The cell of [row] that is on at [time]: the first one ending after it. */
    public static ProgramGridCell getCellAt(LinearLayout row, LocalDateTime time) {
        for (int i = 0; i < row.getChildCount(); i++) {
            if (!(row.getChildAt(i) instanceof ProgramGridCell)) continue;
            ProgramGridCell cell = (ProgramGridCell) row.getChildAt(i);
            if (cell.getProgram().getEndDate() != null && cell.getProgram().getEndDate().isAfter(time)) return cell;
        }
        return null;
    }

    public static void getScheduleRowsAsync(Fragment fragment, String seriesTimerId, final Presenter presenter, final MutableObjectAdapter<Row> rowAdapter) {
        TvManagerHelperKt.getScheduleRows(fragment, seriesTimerId, timerMap -> {
            for (Map.Entry<LocalDate, ? extends List<BaseItemDto>> entry : timerMap.entrySet()) {
                addRow(fragment.getContext(), entry.getValue(), presenter, rowAdapter);
            }
            return null;
        });
    }

    private static void addRow(Context context, List<BaseItemDto> timers, Presenter presenter, MutableObjectAdapter<Row> rowAdapter) {
        ItemRowAdapter scheduledAdapter = new ItemRowAdapter(context, timers, presenter, rowAdapter, true);
        scheduledAdapter.Retrieve();
        ListRow scheduleRow = new ListRow(new HeaderItem(TimeUtils.getFriendlyDate(context, timers.get(0).getStartDate(), true)), scheduledAdapter);
        rowAdapter.add(scheduleRow);
    }
}
