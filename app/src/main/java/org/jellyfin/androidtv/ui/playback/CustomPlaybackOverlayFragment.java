package org.jellyfin.androidtv.ui.playback;

import static org.koin.java.KoinJavaComponent.inject;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.media.AudioManager;
import android.os.AsyncTask;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Toast;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.Fragment;
import androidx.leanback.app.RowsSupportFragment;
import androidx.leanback.widget.ArrayObjectAdapter;
import androidx.leanback.widget.HeaderItem;
import androidx.leanback.widget.ListRow;
import androidx.leanback.widget.OnItemViewClickedListener;
import androidx.leanback.widget.Presenter;
import androidx.leanback.widget.Row;
import androidx.leanback.widget.RowPresenter;
import androidx.lifecycle.Lifecycle;

import org.jellyfin.androidtv.R;
import org.jellyfin.androidtv.constant.CustomMessage;
import org.jellyfin.androidtv.data.repository.CustomMessageRepository;
import org.jellyfin.androidtv.data.service.BackgroundService;
import org.jellyfin.androidtv.databinding.OverlayTvGuideBinding;
import org.jellyfin.androidtv.databinding.VlcPlayerInterfaceBinding;
import org.jellyfin.androidtv.ui.GuideChannelHeader;
import org.jellyfin.androidtv.ui.GuidePagingButton;
import org.jellyfin.androidtv.ui.HorizontalScrollViewListener;
import org.jellyfin.androidtv.ui.LiveProgramDetailPopup;
import org.jellyfin.androidtv.ui.ObservableHorizontalScrollView;
import org.jellyfin.androidtv.ui.ObservableScrollView;
import org.jellyfin.androidtv.ui.ProgramGridCell;
import org.jellyfin.androidtv.ui.playback.overlay.ReplayStartOver;
import org.jellyfin.androidtv.ui.ScrollViewListener;
import org.jellyfin.androidtv.ui.itemhandling.BaseItemPersonBaseRowItem;
import org.jellyfin.androidtv.ui.itemhandling.ChapterItemInfoBaseRowItem;
import org.jellyfin.androidtv.ui.itemhandling.ItemRowAdapter;
import org.jellyfin.androidtv.ui.livetv.ChannelStep;
import org.jellyfin.androidtv.ui.livetv.GuidePageSizeKt;
import org.jellyfin.androidtv.ui.livetv.LiveTvGuide;
import org.jellyfin.androidtv.ui.livetv.LiveTvGuideFragment;
import org.jellyfin.androidtv.ui.livetv.LiveTvGuideFragmentHelperKt;
import org.jellyfin.androidtv.ui.livetv.TvManager;
import org.jellyfin.androidtv.ui.navigation.Destinations;
import org.jellyfin.androidtv.ui.navigation.NavigationRepository;
import org.jellyfin.androidtv.ui.playback.overlay.LeanbackOverlayFragment;
import org.jellyfin.androidtv.ui.presentation.CardPresenter;
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter;
import org.jellyfin.androidtv.ui.presentation.PositionableListRowPresenter;
import org.jellyfin.androidtv.util.CoroutineUtils;
import org.jellyfin.androidtv.util.DateTimeExtensionsKt;
import org.jellyfin.androidtv.util.ImageHelper;
import org.jellyfin.androidtv.util.InfoLayoutHelper;
import org.jellyfin.androidtv.preference.UserSettingPreferences;
import org.jellyfin.androidtv.util.TextUtilsKt;
import org.jellyfin.androidtv.util.TimeUtils;
import org.jellyfin.androidtv.util.Utils;
import org.jellyfin.androidtv.util.apiclient.EmptyResponse;
import org.jellyfin.androidtv.util.apiclient.ReportingHelper;
import org.jellyfin.androidtv.util.sdk.BaseItemExtensionsKt;
import org.jellyfin.sdk.model.api.BaseItemDto;
import org.jellyfin.sdk.model.api.BaseItemKind;
import org.jellyfin.sdk.model.api.ChapterInfo;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import kotlin.Lazy;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;
import timber.log.Timber;

public class CustomPlaybackOverlayFragment extends Fragment implements LiveTvGuide, View.OnKeyListener {
    protected VlcPlayerInterfaceBinding binding;
    private OverlayTvGuideBinding tvGuideBinding;

    private RowsSupportFragment mPopupRowsFragment;
    private ListRow mChapterRow;
    private ArrayObjectAdapter mPopupRowAdapter;
    private PositionableListRowPresenter mPopupRowPresenter;

    //Live guide items
    private static final int GUIDE_HOURS = 9;
    // Channels per page: a shorter page on a small TV (guidePageSize), quick to build
    private int mGuidePageSize = GuidePageSizeKt.GUIDE_PAGE_SIZE_SMALL;
    // The channel list is on its way (built ahead or opened): a second ask waits for it
    private boolean mGuideChannelsLoading = false;
    // A page is on its way (programmes, then rows): an open waits for it, it focuses when done
    private boolean mGuidePageBuilding = false;
    // The row to focus on open: the playing channel's, from the page built last
    private View mGuideFocusRow;
    // When the guide was asked for (PlayerTiming in logcat), 0 when not timing
    private long mGuideOpenMs = 0;
    // Recent channels (the channels button, or Down while a channel plays)
    private RecentChannelsPanel mRecentChannels;
    private final Runnable mLivePrewarm = this::prewarmLive;

    BaseItemDto mSelectedProgram;
    RelativeLayout mSelectedProgramView;
    private boolean mGuideVisible = false;
    private LocalDateTime mCurrentGuideStart;
    private LocalDateTime mCurrentGuideEnd;
    private int mCurrentDisplayChannelStartNdx = 0;
    private int mCurrentDisplayChannelEndNdx = 0;
    private List<BaseItemDto> mAllChannels;
    private UUID mFirstFocusChannelId;

    private List<BaseItemDto> mItemsToPlay;

    private Animation fadeOut;
    private Animation slideUp;
    private Animation slideDown;
    private Animation showPopup;
    private Animation hidePopup;
    private final Handler mHandler = new Handler();
    private Runnable mHideTask;

    private AudioManager mAudioManager;

    private boolean mFadeEnabled = false;
    private boolean mIsVisible = false;
    private boolean mPopupPanelVisible = false;
    private boolean navigating = false;

    protected LeanbackOverlayFragment leanbackOverlayFragment;

    private final Lazy<org.jellyfin.sdk.api.client.ApiClient> api = inject(org.jellyfin.sdk.api.client.ApiClient.class);
    private final Lazy<MediaManager> mediaManager = inject(MediaManager.class);
    private final Lazy<VideoQueueManager> videoQueueManager = inject(VideoQueueManager.class);
    private final Lazy<PlaybackControllerContainer> playbackControllerContainer = inject(PlaybackControllerContainer.class);
    private final Lazy<CustomMessageRepository> customMessageRepository = inject(CustomMessageRepository.class);
    private final Lazy<NavigationRepository> navigationRepository = inject(NavigationRepository.class);
    private final Lazy<BackgroundService> backgroundService = inject(BackgroundService.class);
    private final Lazy<ImageHelper> imageHelper = inject(ImageHelper.class);
    private final Lazy<ReportingHelper> reportingHelper = inject(ReportingHelper.class);
    private final Lazy<org.jellyfin.androidtv.preference.UserPreferences> userPreferences = inject(org.jellyfin.androidtv.preference.UserPreferences.class);

    // Trickplay scrub auto-confirm: when the user stops pressing D-pad left/right
    // during scrub mode, this fires after 1.5s to confirm the seek and restore play state.
    private final Handler seekAutoConfirmHandler = new Handler(android.os.Looper.getMainLooper());
    private boolean wasPlayingBeforeScrub = false;
    private final Runnable seekAutoConfirmRunnable = () -> {
        if (getActivity() == null) return;
        View focused = requireActivity().getCurrentFocus();
        if (focused != null) {
            focused.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER));
            focused.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER));
        }
        if (wasPlayingBeforeScrub) {
            seekAutoConfirmHandler.postDelayed(() -> {
                PlaybackController pc = playbackControllerContainer.getValue().getPlaybackController();
                if (!pc.isPlaying() && pc.hasInitializedVideoManager()) {
                    pc.play(pc.getCurrentPosition());
                }
            }, 200);
        }
    };

    private final PlaybackOverlayFragmentHelper helper = new PlaybackOverlayFragmentHelper(this);

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // stop any audio that may be playing
        mediaManager.getValue().stopAudio(true);

        mAudioManager = (AudioManager) requireContext().getSystemService(Context.AUDIO_SERVICE);
        if (mAudioManager == null) {
            Timber.e("Unable to get audio manager");
            Utils.showToast(requireContext(), R.string.msg_cannot_play_time);
            return;
        }

        requireActivity().setVolumeControlStream(AudioManager.STREAM_MUSIC);

        mItemsToPlay = videoQueueManager.getValue().getCurrentVideoQueue();
        if (mItemsToPlay == null || mItemsToPlay.isEmpty()) return;

        int mediaPosition = videoQueueManager.getValue().getCurrentMediaPosition();

        playbackControllerContainer.getValue().setPlaybackController(new PlaybackController(mItemsToPlay, this, mediaPosition));

        // setup fade task
        mHideTask = () -> {
            if (mIsVisible) {
                leanbackOverlayFragment.hideOverlay();
            }
        };

        backgroundService.getValue().disable();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = VlcPlayerInterfaceBinding.inflate(inflater, container, false);
        binding.textClock.setVideoPlayer(true);

        // inject the RowsSupportFragment in the popup container
        if (getChildFragmentManager().findFragmentById(R.id.rows_area) == null) {
            mPopupRowsFragment = new RowsSupportFragment();
            getChildFragmentManager().beginTransaction()
                    .replace(R.id.rows_area, mPopupRowsFragment).commit();
        } else {
            mPopupRowsFragment = (RowsSupportFragment) getChildFragmentManager()
                    .findFragmentById(R.id.rows_area);
        }

        mPopupRowPresenter = new PositionableListRowPresenter();
        mPopupRowAdapter = new ArrayObjectAdapter(mPopupRowPresenter);
        mPopupRowsFragment.setAdapter(mPopupRowAdapter);
        mPopupRowsFragment.setOnItemViewClickedListener(itemViewClickedListener);

        // And the Live Guide element
        tvGuideBinding = OverlayTvGuideBinding.inflate(inflater, container, false);
        binding.getRoot().addView(tvGuideBinding.getRoot());
        // Hidden as INVISIBLE, not GONE: the page built ahead is measured and laid out while
        // hidden, so the first open only draws it (GONE left all of it to the open: 2.2 s on the Sony)
        tvGuideBinding.getRoot().setVisibility(View.INVISIBLE);
        mGuidePageSize = GuidePageSizeKt.guidePageSize(requireContext());

        mRecentChannels = new RecentChannelsPanel(this, binding.getRoot(), id -> {
            hideRecentChannels();
            switchChannel(id, false);
            return kotlin.Unit.INSTANCE;
        }, () -> {
            hideRecentChannels();
            return kotlin.Unit.INSTANCE;
        }, up -> {
            hideRecentChannels();
            stepChannel(up);
            return kotlin.Unit.INSTANCE;
        });

        binding.getRoot().setOnTouchListener((v, event) -> {
            //and then manage our fade timer
            if (mFadeEnabled) startFadeTimer();

            Timber.d("Got touch event.");
            return false;
        });

        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        if (mItemsToPlay == null || mItemsToPlay.isEmpty()) {
            Utils.showToast(requireContext(), getString(R.string.msg_no_playable_items));
            closePlayer();
            return;
        }

        PlaybackController playbackController = playbackControllerContainer.getValue().getPlaybackController();

        if (playbackController != null) {
            playbackController.init(new VideoManager(requireActivity(), view, helper), this);
        }
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();

        dismissProgramOptions();
        // A guide page still being built would add its rows to a fragment that is gone (#182)
        if (mDisplayProgramsTask != null) mDisplayProgramsTask.cancel(true);
        mHandler.removeCallbacks(mLivePrewarm);
        mRecentChannels = null;
        mGuideFocusRow = null;
        binding = null;
        // To fix race condition in hide timer
        mIsVisible = false;
    }

    @Override
    public void onActivityCreated(Bundle savedInstanceState) {
        super.onActivityCreated(savedInstanceState);
        if (mItemsToPlay == null || mItemsToPlay.isEmpty()) return;

        prepareOverlayFragment();

        //pre-load animations
        fadeOut = AnimationUtils.loadAnimation(requireContext(), R.anim.fade_out);
        fadeOut.setAnimationListener(hideAnimationListener);
        slideDown = AnimationUtils.loadAnimation(requireContext(), R.anim.slide_top_in);
        slideUp = AnimationUtils.loadAnimation(requireContext(), R.anim.slide_bottom_in);
        slideDown.setAnimationListener(showAnimationListener);
        setupPopupAnimations();

        //live guide
        tvGuideBinding.channelsStatus.setTextColor(Color.GRAY);
        tvGuideBinding.filterStatus.setTextColor(Color.GRAY);

        tvGuideBinding.programRows.setFocusable(false);
        tvGuideBinding.programVScroller.setScrollViewListener(new ScrollViewListener() {
            @Override
            public void onScrollChanged(ObservableScrollView scrollView, int x, int y, int oldx, int oldy) {
                tvGuideBinding.channelScroller.scrollTo(x, y);
            }
        });

        tvGuideBinding.channelScroller.setScrollViewListener(new ScrollViewListener() {
            @Override
            public void onScrollChanged(ObservableScrollView scrollView, int x, int y, int oldx, int oldy) {
                tvGuideBinding.programVScroller.scrollTo(x, y);
            }
        });

        tvGuideBinding.timelineHScroller.setFocusable(false);
        tvGuideBinding.timelineHScroller.setFocusableInTouchMode(false);
        tvGuideBinding.timeline.setFocusable(false);
        tvGuideBinding.timeline.setFocusableInTouchMode(false);
        tvGuideBinding.channelScroller.setFocusable(false);
        tvGuideBinding.channelScroller.setFocusableInTouchMode(false);

        tvGuideBinding.programHScroller.setScrollViewListener(new HorizontalScrollViewListener() {
            @Override
            public void onScrollChanged(ObservableHorizontalScrollView scrollView, int x, int y, int oldx, int oldy) {
                tvGuideBinding.timelineHScroller.scrollTo(x, y);
            }
        });
        tvGuideBinding.programHScroller.setFocusable(false);
        tvGuideBinding.programHScroller.setFocusableInTouchMode(false);

        tvGuideBinding.channels.setFocusable(false);
        tvGuideBinding.channelScroller.setFocusable(false);

        // register to receive message from popup
        CoroutineUtils.readCustomMessagesOnLifecycle(getLifecycle(), customMessageRepository.getValue(), message -> {
            if (message.equals(CustomMessage.ActionComplete.INSTANCE)) dismissProgramOptions();
            return null;
        });

        int startPos = getArguments().getInt("Position", 0);

        // start playing
        playbackControllerContainer.getValue().getPlaybackController().play(startPos);
        leanbackOverlayFragment.updatePlayState();

        // Set initial skip overlay state
        updateSkipUi();
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);

        requireActivity().getOnBackPressedDispatcher().addCallback(this, backPressedCallback);
    }

    private void prepareOverlayFragment() {
        leanbackOverlayFragment = (LeanbackOverlayFragment) getChildFragmentManager().findFragmentById(R.id.leanback_fragment);
        if (leanbackOverlayFragment != null) {
            leanbackOverlayFragment.initFromView(this);
            leanbackOverlayFragment.mediaInfoChanged();
            leanbackOverlayFragment.setOnKeyInterceptListener(keyListener);
        }
    }

    private void setupPopupAnimations() {
        showPopup = AnimationUtils.loadAnimation(requireContext(), R.anim.slide_bottom_in);
        showPopup.setAnimationListener(new Animation.AnimationListener() {
            @Override
            public void onAnimationStart(Animation animation) {
                binding.popupArea.setVisibility(View.VISIBLE);
            }

            @Override
            public void onAnimationEnd(Animation animation) {
                binding.popupArea.requestFocus();
            }

            @Override
            public void onAnimationRepeat(Animation animation) {
            }
        });
        hidePopup = AnimationUtils.loadAnimation(requireContext(), R.anim.fade_out);
        hidePopup.setAnimationListener(new Animation.AnimationListener() {
            @Override
            public void onAnimationStart(Animation animation) {
            }

            @Override
            public void onAnimationEnd(Animation animation) {
                binding.popupArea.setVisibility(View.GONE);
            }

            @Override
            public void onAnimationRepeat(Animation animation) {
            }
        });
    }

    private AudioManager.OnAudioFocusChangeListener mAudioFocusChanged = new AudioManager.OnAudioFocusChangeListener() {
        @Override
        public void onAudioFocusChange(int focusChange) {
            switch (focusChange) {
                case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                    playbackControllerContainer.getValue().getPlaybackController().pause();
                    break;
                case AudioManager.AUDIOFOCUS_LOSS:
                    // We don't do anything here on purpose
                    // On the Nexus we get this notification erroneously when first starting up
                    // and in any instance that we navigate away from our page, we already handle
                    // stopping video and handing back audio focus
                    break;
            }
        }
    };

    private OnItemViewClickedListener itemViewClickedListener = new OnItemViewClickedListener() {
        @Override
        public void onItemClicked(Presenter.ViewHolder itemViewHolder, Object item,
                                  RowPresenter.ViewHolder rowViewHolder, Row row) {
            if (item instanceof ChapterItemInfoBaseRowItem) {
                ChapterItemInfoBaseRowItem rowItem = (ChapterItemInfoBaseRowItem) item;
                Long start = rowItem.getChapterInfo().getStartPositionTicks() / 10000;
                playbackControllerContainer.getValue().getPlaybackController().seek(start);
                hidePopupPanel();
            } else if (item instanceof BaseItemDto) {
                hidePopupPanel();
                switchChannel(((BaseItemDto) item).getId());
            } else if (item instanceof BaseItemPersonBaseRowItem) {
                BaseItemPersonBaseRowItem rowItem = (BaseItemPersonBaseRowItem) item;
                hidePopupPanel();
                closePlayer();
                if (rowItem.getItemId() != null) {
                    navigationRepository.getValue().navigate(Destinations.INSTANCE.itemDetails(rowItem.getItemId(), null));
                }
            }
        }
    };

    private OnBackPressedCallback backPressedCallback = new OnBackPressedCallback(true) {
        @Override
        public void handleOnBackPressed() {
            if (isRecentChannelsShowing()) {
                hideRecentChannels();
            } else if (mPopupPanelVisible) {
                // back should just hide the popup panel
                hidePopupPanel();
                leanbackOverlayFragment.hideOverlay();

                // also close this if live tv
                if (playbackControllerContainer.getValue().getPlaybackController().isLiveTv()) hide();
            } else if (mGuideVisible) {
                hideGuide();
            } else {
                closePlayer();
            }
        }
    };

    // The press (its down time) that skipped forward or back, so its release doesn't again
    private long mSkipPressTime = -1;

    @Override
    public boolean onKey(View v, int keyCode, KeyEvent event) {
        if (isRecentChannelsShowing() && keyCode == KeyEvent.KEYCODE_MEDIA_STOP) {
            if (event.getAction() == KeyEvent.ACTION_UP) closePlayer();
            return true;
        }
        // Play and pause work with the recent channels open too
        if (isRecentChannelsShowing() && !LivePlayerKeys.isPlayPauseKey(keyCode)) {
            // The row handles its own keys (RecentChannelsPanel); one that gets here anyway closes it.
            // On the press: the release of the Down that opened the row comes here too
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN) {
                    hideRecentChannels();
                    stepChannel(keyCode == KeyEvent.KEYCODE_CHANNEL_UP);
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        || keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                    hideRecentChannels();
                }
            }
            return true;
        }
        if (event.isLongPress()) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if (!mGuideVisible)
                    return true; // the closed guide keeps its last cell; OK isn't for it
                if (mSelectedProgramView instanceof ProgramGridCell)
                    showProgramOptions();
                else if (mSelectedProgramView instanceof GuideChannelHeader)
                    CustomPlaybackOverlayFragmentHelperKt.toggleFavorite(this);
                return true;
            }
        } else if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                event.startTracking();
                return true;
            }
        } else if (event.getAction() == KeyEvent.ACTION_UP) {
            if (keyListener.onKey(v, keyCode, event)) return true;

            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if ((event.getFlags() & KeyEvent.FLAG_CANCELED_LONG_PRESS) == 0) {
                    if (mGuideVisible && mSelectedProgramView instanceof ProgramGridCell && mSelectedProgram != null && mSelectedProgram.getChannelId() != null) {
                        if (mSelectedProgram.getStartDate().isBefore(LocalDateTime.now()))
                            switchChannel(mSelectedProgram.getChannelId());
                        else
                            showProgramOptions();
                        return true;
                    } else if (mGuideVisible && mSelectedProgramView instanceof GuideChannelHeader) {
                        switchChannel(((GuideChannelHeader) mSelectedProgramView).getChannel().getId(), false);
                        return true;
                    }
                }
                return false;
            }

            if (mGuideVisible) {
                // The focus is in the guide, so the controls' own key listener doesn't get these
                if (keyCode == KeyEvent.KEYCODE_MEDIA_STOP) {
                    closePlayer();
                    return true;
                }
                UUID tuneTo = LivePlayerKeys.channelForPlayKey(keyCode, selectedGuideChannelId(), playingChannelId());
                if (tuneTo != null) {
                    switchChannel(tuneTo);
                    return true;
                }
            }

            PlaybackController playbackController = playbackControllerContainer.getValue().getPlaybackController();

            if (playbackController != null) {
                if ((keyCode == KeyEvent.KEYCODE_CHANNEL_UP || keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN)
                        && playbackController.isLiveTv() && !mGuideVisible) {
                    stepChannel(keyCode == KeyEvent.KEYCODE_CHANNEL_UP);
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY) {
                    playbackController.play(0);
                    return true;
                } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                    playbackController.pause();
                    return true;
                } else if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    playbackController.playPause();
                    return true;
                } else if (event.getDownTime() == mSkipPressTime) {
                    // Its press already skipped: a gamepad's shoulder buttons skipped twice
                    return true;
                } else if (keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || keyCode == KeyEvent.KEYCODE_BUTTON_R1 || keyCode == KeyEvent.KEYCODE_BUTTON_R2) {
                    playbackController.fastForward();
                    return true;
                } else if (keyCode == KeyEvent.KEYCODE_MEDIA_REWIND || keyCode == KeyEvent.KEYCODE_BUTTON_L1 || keyCode == KeyEvent.KEYCODE_BUTTON_L2) {
                    playbackController.rewind();
                    return true;
                }
            }
        }

        return false;
    }

    /** The channel whose name or programme has the focus in the guide over the picture; null when there is none. */
    private UUID selectedGuideChannelId() {
        if (mSelectedProgramView instanceof GuideChannelHeader) return ((GuideChannelHeader) mSelectedProgramView).getChannel().getId();
        return mSelectedProgram != null ? mSelectedProgram.getChannelId() : null;
    }

    public void refreshFavorite(UUID channelId) {
        int ndx = TvManager.getAllChannelsIndex(channelId);
        if (ndx < 0) return;
        BaseItemDto channel = TvManager.getChannel(ndx);
        for (int i = 0; i < tvGuideBinding.channels.getChildCount(); i++) {
            // The paging rows above and below the channels are plain views.
            if (!(tvGuideBinding.channels.getChildAt(i) instanceof GuideChannelHeader)) continue;
            GuideChannelHeader gch = (GuideChannelHeader) tvGuideBinding.channels.getChildAt(i);
            if (gch.getChannel().getId().equals(channelId)) {
                gch.setChannel(channel);
                gch.refreshFavorite();
            }
        }
    }

    private View.OnKeyListener keyListener = new View.OnKeyListener() {
        @Override
        public boolean onKey(View v, int keyCode, KeyEvent event) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (!mGuideVisible)
                    leanbackOverlayFragment.setShouldShowOverlay(true);
                else {
                    leanbackOverlayFragment.setShouldShowOverlay(false);
                    leanbackOverlayFragment.hideOverlay();
                }

                if (binding.skipOverlay.getVisible()) {
                    // Hide without doing anything
                    if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                        clearSkipOverlay();
                        return true;
                    }

                    // Hide with skip/next action
                    if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                        // Capture values before clearing
                        kotlin.jvm.functions.Function0<kotlin.Unit> onPlayNext = binding.skipOverlay.getOnPlayNext();
                        Long targetPosition = binding.skipOverlay.getTargetPositionMs();

                        // Clear overlay immediately to hide button
                        clearSkipOverlay();

                        if (onPlayNext != null) {
                            // Invoke the callback (which will call playbackController.next())
                            onPlayNext.invoke();
                        } else if (targetPosition != null) {
                            // Regular skip - seek to target position
                            playbackControllerContainer.getValue().getPlaybackController().seek(targetPosition, true);
                        }

                        leanbackOverlayFragment.setShouldShowOverlay(false);
                        return true;
                    }
                }

                if (keyCode == KeyEvent.KEYCODE_MEDIA_STOP) {
                    closePlayer();
                    return true;
                }

                if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                    if (mPopupPanelVisible) {
                        // back should just hide the popup panel
                        hidePopupPanel();
                        leanbackOverlayFragment.hideOverlay();

                        // also close this if live tv
                        if (playbackControllerContainer.getValue().getPlaybackController().isLiveTv()) hide();
                        return true;
                    } else if (mGuideVisible) {
                        hideGuide();
                        return true;
                    }
                }

                if (playbackControllerContainer.getValue().getPlaybackController().isLiveTv() && !mPopupPanelVisible && !mGuideVisible && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (!leanbackOverlayFragment.isControlsOverlayVisible()) {
                        leanbackOverlayFragment.setShouldShowOverlay(false);
                        leanbackOverlayFragment.hideOverlay();
                        showQuickChannelChanger();
                        return true;
                    }
                }

                if (mPopupPanelVisible && !mGuideVisible && keyCode == KeyEvent.KEYCODE_DPAD_LEFT && mPopupRowPresenter.getPosition() == 0) {
                    mPopupRowsFragment.requireView().requestFocus();
                    mPopupRowPresenter.setPosition(0);
                    return true;
                }
                if (mGuideVisible) {
                    if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                        // go back to normal
                        hideGuide();
                        return true;
                    } else if ((keyCode == KeyEvent.KEYCODE_MEDIA_PLAY || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) &&
                            (mSelectedProgram != null && mSelectedProgram.getChannelId() != null)) {
                        // tune to the current channel
                        switchChannel(mSelectedProgram.getChannelId());
                        return true;
                    } else {
                        return true;
                    }
                }

                if (LivePlayerKeys.opensLiveGuide(keyCode, playbackControllerContainer.getValue().getPlaybackController().isLiveTv())) {
                    showGuide();
                    return true;
                }

                if (mIsVisible && (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_B || keyCode == KeyEvent.KEYCODE_ESCAPE)) {
                    //back should just hide the panel
                    hide();
                    return true;
                }

                if (keyCode != KeyEvent.KEYCODE_BACK && keyCode != KeyEvent.KEYCODE_BUTTON_B && keyCode != KeyEvent.KEYCODE_ESCAPE) {
                    if (mPopupPanelVisible) {
                        // up or down should close panel
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                            hidePopupPanel();
                            if (playbackControllerContainer.getValue().getPlaybackController().isLiveTv())
                                hide(); //also close this if live tv
                            return true;
                        } else {
                            return false;
                        }
                    }

                    // Control fast forward and rewind if overlay hidden and not showing live TV
                    if (!playbackControllerContainer.getValue().getPlaybackController().isLiveTv()) {
                        if (keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || keyCode == KeyEvent.KEYCODE_BUTTON_R1 || keyCode == KeyEvent.KEYCODE_BUTTON_R2) {
                            mSkipPressTime = event.getDownTime();
                            playbackControllerContainer.getValue().getPlaybackController().fastForward();
                            setFadingEnabled(true);
                            return true;
                        }

                        if (keyCode == KeyEvent.KEYCODE_MEDIA_REWIND || keyCode == KeyEvent.KEYCODE_BUTTON_L1 || keyCode == KeyEvent.KEYCODE_BUTTON_L2) {
                            mSkipPressTime = event.getDownTime();
                            playbackControllerContainer.getValue().getPlaybackController().rewind();
                            setFadingEnabled(true);
                            return true;
                        }

                        // D-pad left/right on seekbar: trickplay ON uses Leanback scrub mode
                        // with auto-confirm after 1.5s; trickplay OFF does immediate skip.
                        if (leanbackOverlayFragment.isControlsOverlayVisible()) {
                            View focusedView = requireActivity().getCurrentFocus();
                            boolean isProgressBarFocused = focusedView instanceof androidx.leanback.widget.PlaybackTransportRowView
                                    || (focusedView != null && focusedView.getParent() instanceof androidx.leanback.widget.PlaybackTransportRowView);
                            if (isProgressBarFocused && (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || keyCode == KeyEvent.KEYCODE_DPAD_LEFT)) {
                                boolean trickPlayEnabled = userPreferences.getValue().get(org.jellyfin.androidtv.preference.UserPreferences.Companion.getTrickPlayEnabled());
                                if (trickPlayEnabled) {
                                    // Save play state on first scrub press for restore after auto-confirm
                                    if (!seekAutoConfirmHandler.hasCallbacks(seekAutoConfirmRunnable)) {
                                        wasPlayingBeforeScrub = playbackControllerContainer.getValue().getPlaybackController().isPlaying();
                                    }
                                    seekAutoConfirmHandler.removeCallbacks(seekAutoConfirmRunnable);
                                    seekAutoConfirmHandler.postDelayed(seekAutoConfirmRunnable, 1500);
                                } else {
                                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                                        playbackControllerContainer.getValue().getPlaybackController().fastForward();
                                    } else {
                                        playbackControllerContainer.getValue().getPlaybackController().rewind();
                                    }
                                    leanbackOverlayFragment.updateCurrentPosition();
                                    return true;
                                }
                            }
                        }
                    }

                    if (!mIsVisible) {
                        if (!playbackControllerContainer.getValue().getPlaybackController().isLiveTv()) {
                            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                                setFadingEnabled(true);
                                return true;
                            }

                            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                                setFadingEnabled(true);
                                return true;
                            }
                        }

                        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
                                && playbackControllerContainer.getValue().getPlaybackController().canSeek()) {
                            // if the player is playing and the overlay is hidden, this will pause
                            // if the player is paused and then 'back' is pressed to hide the overlay, this will play
                            playbackControllerContainer.getValue().getPlaybackController().playPause();
                            return true;
                        }
                    }

                    //and then manage our fade timer
                    if (mFadeEnabled) startFadeTimer();
                }
            }

            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    leanbackOverlayFragment.getPlayerGlue().setInjectedViewsVisibility();
            }

            return false;
        }
    };

    public LocalDateTime getCurrentLocalStartDate() {
        return mCurrentGuideStart;
    }

    public LocalDateTime getCurrentLocalEndDate() {
        return mCurrentGuideEnd;
    }

    public void switchChannel(UUID id) {
        switchChannel(id, true);
    }

    /**
     * Channel Up / Channel Down on a TV remote (sent over HDMI-CEC): the next or previous channel
     * in the guide's order (#56). The channel list is loaded first if the guide hasn't been opened.
     */
    private void stepChannel(boolean up) {
        List<BaseItemDto> channels = TvManager.getAllChannels();
        if (channels == null || channels.isEmpty()) {
            TvManager.loadAllChannels(this, ndx -> {
                List<BaseItemDto> loaded = TvManager.getAllChannels();
                if (loaded != null && !loaded.isEmpty() && isAdded()) stepChannel(up);
                return null;
            });
            return;
        }
        PlaybackController playbackController = playbackControllerContainer.getValue().getPlaybackController();
        if (playbackController == null || playbackController.getCurrentlyPlayingItem() == null) return;
        int current = TvManager.getAllChannelsIndex(playingChannelId());
        int next = ChannelStep.steppedChannelIndex(current, channels.size(), up);
        if (next < 0 || next == current) return;
        switchChannel(channels.get(next).getId(), false);
    }

    public void switchChannel(UUID id, boolean hideGuide) {
        if (id.equals(playingChannelId())) {
            // same channel, just dismiss overlay
            if (hideGuide)
                hideGuide();
        } else {
            playbackControllerContainer.getValue().getPlaybackController().stop();
            if (hideGuide)
                hideGuide();

            CustomPlaybackOverlayFragmentHelperKt.playChannel(this, id);
        }
    }

    private void startFadeTimer() {
        mFadeEnabled = true;
        mHandler.removeCallbacks(mHideTask);
        mHandler.postDelayed(mHideTask, 6000);
        WindowCompat.setDecorFitsSystemWindows(requireActivity().getWindow(), false);
        WindowCompat.getInsetsController(requireActivity().getWindow(), requireActivity().getWindow().getDecorView()).hide(WindowInsetsCompat.Type.systemBars());
    }

    @Override
    public void onResume() {
        super.onResume();

        // Close player when resuming without a valid playback controller
        if (playbackControllerContainer.getValue().getPlaybackController() == null || !playbackControllerContainer.getValue().getPlaybackController().hasFragment()) {
            closePlayer();

            return;
        }
        
        // Notify SyncPlay of app resume
        playbackControllerContainer.getValue().getPlaybackController().onResume();

        // Hide system bars
        WindowCompat.setDecorFitsSystemWindows(requireActivity().getWindow(), false);
        WindowInsetsControllerCompat insetsController = WindowCompat.getInsetsController(requireActivity().getWindow(), requireActivity().getWindow().getDecorView());
        insetsController.hide(WindowInsetsCompat.Type.systemBars());
        insetsController.setSystemBarsBehavior(
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        );

        if (mAudioManager.requestAudioFocus(mAudioFocusChanged, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Timber.e("Unable to get audio focus");
            Utils.showToast(requireContext(), R.string.msg_cannot_play_time);
            return;
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        if (mItemsToPlay == null || mItemsToPlay.isEmpty()) return;

        setPlayPauseActionState(0);
        
        // Notify SyncPlay of app pause
        if (playbackControllerContainer.getValue().getPlaybackController() != null) {
            playbackControllerContainer.getValue().getPlaybackController().onPause();
        }

        // give back audio focus
        mAudioManager.abandonAudioFocus(mAudioFocusChanged);
    }

    @Override
    public void onStop() {
        super.onStop();
        Timber.i("Stopping!");

        if (leanbackOverlayFragment != null)
            leanbackOverlayFragment.setOnKeyInterceptListener(null);

        // end playback from here if this fragment belongs to the current session.
        // if it doesn't, playback has already been stopped elsewhere, and the references to this have been replaced
        if (playbackControllerContainer.getValue().getPlaybackController() != null && playbackControllerContainer.getValue().getPlaybackController().getFragment() == this) {
            Timber.i("this fragment belongs to the current session, ending it");
            playbackControllerContainer.getValue().getPlaybackController().endPlayback();
        }

        closePlayer();
    }

    public void show() {
        // Already showing!
        if (mIsVisible) return;

        binding.topPanel.startAnimation(slideDown);
        mIsVisible = true;
        updateSkipUi();
    }

    public void hide() {
        // Can't hide what's already hidden
        if (!mIsVisible) return;

        mIsVisible = false;
        binding.topPanel.startAnimation(fadeOut);
        updateSkipUi();
    }

    private void showChapterPanel() {
        setFadingEnabled(false);
        binding.popupArea.startAnimation(showPopup);
        updateSkipUi();
    }

    private void hidePopupPanel() {
        startFadeTimer();
        binding.popupArea.startAnimation(hidePopup);
        mPopupPanelVisible = false;
        updateSkipUi();
    }

    public void showGuide() {
        mGuideOpenMs = SystemClock.uptimeMillis();
        if (isRecentChannelsShowing()) hideRecentChannels();
        hide();
        leanbackOverlayFragment.setShouldShowOverlay(false);
        leanbackOverlayFragment.hideOverlay();
        playbackControllerContainer.getValue().getPlaybackController().mVideoManager.contractVideo(Utils.convertDpToPixel(requireContext(), 300));
        tvGuideBinding.getRoot().setVisibility(View.VISIBLE);
        mGuideVisible = true;
        if (guideNeedsLoad()) {
            // Nothing built yet (or an old page): read it now, unless it is already on its way
            if (!mGuideChannelsLoading && !mGuidePageBuilding) loadGuide();
        } else if (!mGuidePageBuilding) {
            // Built ahead: the playing channel's row (or where the person was on it) at once
            View target = guideFocusTarget(playingChannelId());
            if (target != null) {
                target.requestFocus();
                logGuideShown("built ahead");
            } else {
                // Its channel isn't on this page (switched since): the page around it
                displayChannels(guidePageStartFor(playingChannelId()), mGuidePageSize);
            }
        }
        updateSkipUi();
    }

    private void hideGuide() {
        tvGuideBinding.getRoot().setVisibility(View.INVISIBLE);
        playbackControllerContainer.getValue().getPlaybackController().mVideoManager.setVideoFullSize(true);
        mGuideVisible = false;
        mGuideOpenMs = 0;
        updateSkipUi();
    }

    /** No page, a page from before this half hour, or the channel list changed since it was built. */
    private boolean guideNeedsLoad() {
        return mAllChannels == null
                || mAllChannels != TvManager.getAllChannels()
                || PlayerGuideKt.playerGuideStale(mCurrentGuideStart, LocalDateTime.now());
    }

    /** The channel that plays, or the one a switch is on its way to. */
    @Nullable
    private UUID playingChannelId() {
        PlaybackController playbackController = playbackControllerContainer.getValue().getPlaybackController();
        if (playbackController == null || playbackController.getCurrentlyPlayingItem() == null) return null;
        if (playbackController.getSwitchingToChannel() != null) return playbackController.getSwitchingToChannel();
        return playbackController.getCurrentlyPlayingItem().getId();
    }

    @Nullable
    private static UUID channelOf(@Nullable View view) {
        if (view instanceof ProgramGridCell) {
            BaseItemDto program = ((ProgramGridCell) view).getProgram();
            return program != null ? program.getChannelId() : null;
        }
        if (view instanceof GuideChannelHeader) return ((GuideChannelHeader) view).getChannel().getId();
        return null;
    }

    /** Where focus goes on open: where the person was, if it is the playing channel; else its row. */
    @Nullable
    private View guideFocusTarget(@Nullable UUID channelId) {
        if (channelId == null) return null;
        if (mSelectedProgramView != null && mSelectedProgramView.isAttachedToWindow() && channelId.equals(channelOf(mSelectedProgramView)))
            return mSelectedProgramView;
        if (mGuideFocusRow != null && mGuideFocusRow.isAttachedToWindow() && channelId.equals(mGuideFocusRow.getTag(R.id.guide_row_channel)))
            return mGuideFocusRow;
        for (int i = 0; i < tvGuideBinding.channels.getChildCount(); i++) {
            View header = tvGuideBinding.channels.getChildAt(i);
            if (header instanceof GuideChannelHeader && channelId.equals(((GuideChannelHeader) header).getChannel().getId())) {
                return tvGuideBinding.programRows.getChildAt(i);
            }
        }
        return null;
    }

    private int guidePageStartFor(@Nullable UUID channelId) {
        int ndx = channelId != null ? TvManager.getAllChannelsIndex(channelId) : -1;
        if (ndx < 0) ndx = TvManager.getAllChannelsIndex(TvManager.getLastLiveTvChannel());
        return PlayerGuideKt.playerGuidePageStart(Math.max(ndx, 0), mAllChannels.size(), mGuidePageSize);
    }

    private void logGuideShown(String how) {
        if (mGuideOpenMs == 0) return;
        final long start = mGuideOpenMs;
        mGuideOpenMs = 0;
        // Logged two frames on: the next frame lays out and draws the rows, the one after starts once it is done
        android.view.Choreographer.getInstance().postFrameCallback(frame ->
                android.view.Choreographer.getInstance().postFrameCallback(drawn ->
                        android.util.Log.i("PlayerTiming", "guide shown (" + how + ") +" + (SystemClock.uptimeMillis() - start) + " ms")));
    }

    /**
     * Fills the guide: the channel list the app already has (the guide's, or read when the player
     * started), else read once; then the page around the playing channel. Runs ahead, hidden, when
     * a channel starts ([prewarmLive]) and when the guide opens with nothing built.
     */
    private void loadGuide() {
        tvGuideBinding.spinner.setVisibility(View.VISIBLE);
        fillTimeLine(GUIDE_HOURS);
        List<BaseItemDto> cached = TvManager.getCachedAllChannels();
        if (cached != null && !cached.isEmpty()) {
            showGuideChannels(cached);
            return;
        }
        if (mGuideChannelsLoading) return;
        mGuideChannelsLoading = true;
        final long readStart = SystemClock.uptimeMillis();
        TvManager.loadAllChannels(this, ndx -> {
            mGuideChannelsLoading = false;
            if (!isAdded() || binding == null) return null;
            if (ndx < 0 || TvManager.getAllChannels() == null) {
                tvGuideBinding.spinner.setVisibility(View.GONE);
                // Said only to someone looking; built ahead, the next open tries again
                if (mGuideVisible) Toast.makeText(requireContext(), R.string.msg_unable_load_channels, Toast.LENGTH_LONG).show();
                return null;
            }
            android.util.Log.i("PlayerTiming", "guide channels read: " + TvManager.getAllChannels().size() + " +" + (SystemClock.uptimeMillis() - readStart) + " ms");
            if (TvManager.getAllChannels().isEmpty()) {
                tvGuideBinding.spinner.setVisibility(View.GONE);
                return null;
            }
            showGuideChannels(TvManager.getAllChannels());
            return null;
        });
    }

    private void showGuideChannels(List<BaseItemDto> channels) {
        mAllChannels = channels;
        displayChannels(guidePageStartFor(playingChannelId()), mGuidePageSize);
    }

    public void displayChannels(int start, int max) {
        // GuidePagingButton asks for the main guide's page: never more than this TV's page
        if (max > mGuidePageSize) max = mGuidePageSize;
        int end = start + max;
        if (end > mAllChannels.size()) end = mAllChannels.size();

        mCurrentDisplayChannelStartNdx = start;
        mCurrentDisplayChannelEndNdx = end - 1;
        Timber.d("*** Display channels pre-execute");
        tvGuideBinding.spinner.setVisibility(View.VISIBLE);
        mGuidePageBuilding = true;
        mGuideFocusRow = null;

        tvGuideBinding.channels.removeAllViews();
        tvGuideBinding.programRows.removeAllViews();
        tvGuideBinding.channelsStatus.setText("");
        tvGuideBinding.filterStatus.setText("");
        final CustomPlaybackOverlayFragment self = this;
        TvManager.getProgramsAsync(this, mCurrentDisplayChannelStartNdx, mCurrentDisplayChannelEndNdx, mCurrentGuideStart, mCurrentGuideEnd, new EmptyResponse(getLifecycle()) {
            @Override
            public void onResponse() {
                if (!isActive()) return;
                Timber.d("*** Programs response");
                if (mDisplayProgramsTask != null) mDisplayProgramsTask.cancel(true);
                mDisplayProgramsTask = new DisplayProgramsTask(self);
                mDisplayProgramsTask.execute(mCurrentDisplayChannelStartNdx, mCurrentDisplayChannelEndNdx);
            }
        });
        updateSkipUi();
    }

    /**
     * A channel started: a few seconds on (the tune comes first), the recent channels are read and
     * the guide's page is built, hidden, so both open at once. Built again when the half hour
     * turns, and around a new channel that isn't on the page.
     */
    private void scheduleLivePrewarm() {
        mHandler.removeCallbacks(mLivePrewarm);
        mHandler.postDelayed(mLivePrewarm, PlayerGuideKt.PLAYER_GUIDE_PREWARM_MS);
    }

    private void prewarmLive() {
        if (!isAdded() || binding == null || tvGuideBinding == null) return;
        PlaybackController playbackController = playbackControllerContainer.getValue().getPlaybackController();
        if (playbackController == null || !playbackController.isLiveTv()) return;
        if (mRecentChannels != null) mRecentChannels.prefetch();
        if (!mGuideVisible && !mGuideChannelsLoading && !mGuidePageBuilding) {
            if (guideNeedsLoad()) {
                loadGuide();
            } else if (guideFocusTarget(playingChannelId()) == null) {
                displayChannels(guidePageStartFor(playingChannelId()), mGuidePageSize);
            }
        }
        // Again when the half hour turns (the page's first column goes by)
        mHandler.removeCallbacks(mLivePrewarm);
        mHandler.postDelayed(mLivePrewarm, PlayerGuideKt.msUntilPlayerGuideStale(mCurrentGuideStart, LocalDateTime.now()) + 5_000);
    }

    private boolean isRecentChannelsShowing() {
        return mRecentChannels != null && mRecentChannels.isShowing();
    }

    private void hideRecentChannels() {
        if (mRecentChannels != null) mRecentChannels.hide();
        updateSkipUi();
    }

    private void updateSkipUi() {
        if (binding == null) return;
        binding.skipOverlay.setSkipUiEnabled(!mIsVisible && !mGuideVisible && !mPopupPanelVisible && !isRecentChannelsShowing());
    }

    DisplayProgramsTask mDisplayProgramsTask;

    class DisplayProgramsTask extends AsyncTask<Integer, Integer, Void> {
        private View firstRow;
        private int displayedChannels = 0;
        private final LiveTvGuide guide;

        DisplayProgramsTask(LiveTvGuide guide) {
            super();
            this.guide = guide;
        }

        @Override
        protected void onPreExecute() {
            Timber.d("*** Display programs pre-execute");
            tvGuideBinding.channels.removeAllViews();
            tvGuideBinding.programRows.removeAllViews();
            mFirstFocusChannelId = playbackControllerContainer.getValue().getPlaybackController().getCurrentlyPlayingItem().getId();

            if (mCurrentDisplayChannelStartNdx > 0) {
                // Show a paging row for channels above
                int pageUpStart = mCurrentDisplayChannelStartNdx - mGuidePageSize;
                if (pageUpStart < 0) pageUpStart = 0;

                TextView placeHolder = new TextView(requireContext());
                placeHolder.setHeight(Utils.convertDpToPixel(requireContext(), LiveTvGuideFragment.GUIDE_ROW_HEIGHT_DP));
                tvGuideBinding.channels.addView(placeHolder);
                displayedChannels = 0;

                String label = TextUtilsKt.getLoadChannelsLabel(requireContext(), mAllChannels.get(pageUpStart).getNumber(), mAllChannels.get(mCurrentDisplayChannelStartNdx - 1).getNumber());
                tvGuideBinding.programRows.addView(new GuidePagingButton(requireContext(), guide, pageUpStart, label));
            }
        }

        @Override
        protected Void doInBackground(Integer... params) {
            int start = params[0];
            int end = params[1];

            boolean first = true;

            Timber.d("*** About to iterate programs");
            LinearLayout prevRow = null;
            for (int i = start; i <= end; i++) {
                if (isCancelled()) return null;
                final BaseItemDto channel = TvManager.getChannel(i);
                List<BaseItemDto> programs = TvManager.getProgramsForChannel(channel.getId());
                final LinearLayout row = getProgramRow(programs, channel.getId());
                row.setTag(R.id.guide_row_channel, channel.getId());
                if (first) {
                    first = false;
                    firstRow = row;
                }

                // put focus on the last tuned channel
                if (channel.getId().equals(mFirstFocusChannelId)) {
                    firstRow = row;
                    mFirstFocusChannelId = null; // only do this first time in not while paging around
                }

                // set focus parameters if we are not on first row
                // this makes focus movements more predictable for the grid view
                if (prevRow != null) {
                    TvManager.setFocusParams(row, prevRow, true);
                    TvManager.setFocusParams(prevRow, row, false);
                }
                prevRow = row;

                requireActivity().runOnUiThread(() -> {
                    // Posted before the player closed, run after: the fragment is gone (#182)
                    if (isCancelled()) return;
                    GuideChannelHeader header = getChannelHeader(requireContext(), channel);
                    tvGuideBinding.channels.addView(header);
                    header.loadImage();
                    tvGuideBinding.programRows.addView(row);
                });

                displayedChannels++;
            }
            return null;
        }

        @Override
        protected void onPostExecute(Void aVoid) {
            Timber.d("*** Display programs post execute");
            if (mCurrentDisplayChannelEndNdx < mAllChannels.size() - 1) {
                // Show a paging row for channels below
                int pageDnEnd = mCurrentDisplayChannelEndNdx + mGuidePageSize;
                if (pageDnEnd >= mAllChannels.size()) pageDnEnd = mAllChannels.size() - 1;

                TextView placeHolder = new TextView(requireContext());
                placeHolder.setHeight(Utils.convertDpToPixel(requireContext(), LiveTvGuideFragment.GUIDE_ROW_HEIGHT_DP));
                tvGuideBinding.channels.addView(placeHolder);

                String label = TextUtilsKt.getLoadChannelsLabel(requireContext(), mAllChannels.get(mCurrentDisplayChannelEndNdx + 1).getNumber(), mAllChannels.get(pageDnEnd).getNumber());
                tvGuideBinding.programRows.addView(new GuidePagingButton(requireContext(), guide, mCurrentDisplayChannelEndNdx + 1, label));
            }

            tvGuideBinding.channelsStatus.setText(getResources().getString(R.string.lbl_tv_channel_status, displayedChannels, mAllChannels.size()));
            tvGuideBinding.filterStatus.setText(getResources().getString(R.string.lbl_tv_filter_status, GUIDE_HOURS));

            tvGuideBinding.spinner.setVisibility(View.GONE);
            mGuidePageBuilding = false;
            mGuideFocusRow = firstRow;

            // Built ahead, hidden: focus waits for the open (showGuide)
            if (mGuideVisible && firstRow != null) {
                firstRow.requestFocus();
                logGuideShown("read on open");
            }
        }
    }

    private int currentCellId = 0;

    private GuideChannelHeader getChannelHeader(Context context, BaseItemDto channel) {
        return new GuideChannelHeader(context, this, channel);
    }

    private LinearLayout getProgramRow(List<BaseItemDto> programs, UUID channelId) {
        int guideRowHeightPx = Utils.convertDpToPixel(requireContext(), LiveTvGuideFragment.GUIDE_ROW_HEIGHT_DP);
        int guideRowWidthPerMinPx = Utils.convertDpToPixel(requireContext(), LiveTvGuideFragment.GUIDE_ROW_WIDTH_PER_MIN_DP);

        LinearLayout programRow = new LinearLayout(requireContext());
        if (programs.size() == 0) {

            int minutes = ((Long) ((mCurrentGuideEnd.toInstant(ZoneOffset.UTC).toEpochMilli() - mCurrentGuideStart.toInstant(ZoneOffset.UTC).toEpochMilli()) / 60000)).intValue();
            int slot = 0;

            do {
                BaseItemDto empty = LiveTvGuideFragmentHelperKt.createNoProgramDataBaseItem(
                        getContext(),
                        channelId,
                        mCurrentGuideStart.plusMinutes(30l * slot),
                        mCurrentGuideStart.plusMinutes(30l * (slot + 1))
                );
                ProgramGridCell cell = new ProgramGridCell(requireContext(), this, empty, false);
                cell.setId(currentCellId++);
                cell.setLayoutParams(new ViewGroup.LayoutParams(30 * guideRowWidthPerMinPx, guideRowHeightPx));
                programRow.addView(cell);
                if (slot == 0)
                    cell.setFirst();
                if (slot == (minutes / 30) - 1)
                    cell.setLast();
                slot++;
            } while ((30 * slot) < minutes);

            return programRow;
        }

        LocalDateTime prevEnd = getCurrentLocalStartDate();
        for (BaseItemDto item : programs) {
            LocalDateTime start = item.getStartDate() != null ? item.getStartDate() : getCurrentLocalStartDate();
            if (start.isBefore(getCurrentLocalStartDate())) start = getCurrentLocalStartDate();
            if (start.isAfter(getCurrentLocalEndDate())) continue;
            if (start.isBefore(prevEnd)) continue;

            if (start.isAfter(prevEnd)) {
                BaseItemDto empty = LiveTvGuideFragmentHelperKt.createNoProgramDataBaseItem(
                        getContext(),
                        channelId,
                        prevEnd,
                        start
                );
                ProgramGridCell cell = new ProgramGridCell(requireContext(), this, empty, false);
                cell.setId(currentCellId++);
                cell.setLayoutParams(new ViewGroup.LayoutParams(((Long) ((start.toInstant(ZoneOffset.UTC).toEpochMilli() - prevEnd.toInstant(ZoneOffset.UTC).toEpochMilli()) / 60000)).intValue() * guideRowWidthPerMinPx, guideRowHeightPx));
                programRow.addView(cell);
            }
            LocalDateTime end = item.getEndDate() != null ? item.getEndDate() : getCurrentLocalEndDate();
            if (end.isAfter(getCurrentLocalEndDate())) end = getCurrentLocalEndDate();
            prevEnd = end;
            Long duration = (end.toInstant(ZoneOffset.UTC).toEpochMilli() - start.toInstant(ZoneOffset.UTC).toEpochMilli()) / 60000;
            if (duration > 0) {
                ProgramGridCell program = new ProgramGridCell(requireContext(), this, item, false);
                program.setId(currentCellId++);
                program.setLayoutParams(new ViewGroup.LayoutParams(duration.intValue() * guideRowWidthPerMinPx, guideRowHeightPx));

                if (start.equals(getCurrentLocalStartDate()))
                    program.setFirst();
                if (end.equals(getCurrentLocalEndDate()))
                    program.setLast();

                programRow.addView(program);
            }
        }

        return programRow;
    }

    private void fillTimeLine(int hours) {
        mCurrentGuideStart = LocalDateTime.now();
        mCurrentGuideStart = mCurrentGuideStart
                .withMinute(mCurrentGuideStart.getMinute() >= 30 ? 30 : 0)
                .withSecond(0)
                .withNano(0);

        tvGuideBinding.displayDate.setText(TimeUtils.getFriendlyDate(requireContext(), mCurrentGuideStart));
        mCurrentGuideEnd = mCurrentGuideStart
                .plusHours(hours);
        int oneHour = 60 * Utils.convertDpToPixel(requireContext(), 7);
        int halfHour = 30 * Utils.convertDpToPixel(requireContext(), 7);
        int interval = mCurrentGuideStart.getMinute() >= 30 ? 30 : 60;
        tvGuideBinding.timeline.removeAllViews();

        LocalDateTime current = mCurrentGuideStart;
        while (current.isBefore(mCurrentGuideEnd)) {
            TextView time = new TextView(requireContext());
            time.setText(DateTimeExtensionsKt.getTimeFormatter(getContext()).format(current));
            time.setWidth(interval == 30 ? halfHour : oneHour);
            tvGuideBinding.timeline.addView(time);
            current = current.plusMinutes(interval);
            //after first one, we always go on hours
            interval = 60;
        }
    }

    private Runnable detailUpdateTask = new Runnable() {
        @Override
        public void run() {
            if (!getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) return;
            CustomPlaybackOverlayFragmentHelperKt.refreshSelectedProgram(CustomPlaybackOverlayFragment.this);
        }
    };

    void detailUpdateInternal() {
        tvGuideBinding.guideTitle.setText(mSelectedProgram.getName());
        tvGuideBinding.summary.setText(mSelectedProgram.getOverview());
        //info row
        InfoLayoutHelper.addInfoRow(requireContext(), mSelectedProgram, tvGuideBinding.guideInfoRow, false);
        if (mSelectedProgram.getId() != null) {
            tvGuideBinding.displayDate.setText(TimeUtils.getFriendlyDate(requireContext(), mSelectedProgram.getStartDate()));
        }

        if (mDetailPopup != null && mDetailPopup.isShowing() && mSelectedProgramView != null) {
            mDetailPopup.setContent(mSelectedProgram, ((ProgramGridCell) mSelectedProgramView));
        }
    }

    public void setSelectedProgram(RelativeLayout programView) {
        mSelectedProgramView = programView;
        if (mSelectedProgramView instanceof ProgramGridCell) {
            mSelectedProgram = ((ProgramGridCell) mSelectedProgramView).getProgram();
            mHandler.removeCallbacks(detailUpdateTask);
            mHandler.postDelayed(detailUpdateTask, 500);
        } else if (mSelectedProgramView instanceof GuideChannelHeader) {
            for (int i = 0; i < tvGuideBinding.channels.getChildCount(); i++) {
                if (mSelectedProgramView == tvGuideBinding.channels.getChildAt(i)) {
                    LinearLayout programRow = (LinearLayout) tvGuideBinding.programRows.getChildAt(i);
                    if (programRow == null)
                        return;
                    for (int ii = 0; ii < programRow.getChildCount(); ii++) {
                        ProgramGridCell prog = (ProgramGridCell) programRow.getChildAt(ii);
                        if (prog.getProgram() != null && prog.getProgram().getStartDate().isBefore(LocalDateTime.now()) && prog.getProgram().getEndDate().isAfter(LocalDateTime.now())) {
                            mSelectedProgram = prog.getProgram();
                            if (mSelectedProgram != null) {
                                mHandler.removeCallbacks(detailUpdateTask);
                                mHandler.postDelayed(detailUpdateTask, 500);
                            }
                            return;
                        }
                    }
                }
            }
        }
    }

    public void dismissProgramOptions() {
        if (mDetailPopup != null) mDetailPopup.dismiss();
    }

    private LiveProgramDetailPopup mDetailPopup;

    public void showProgramOptions() {
        if (mSelectedProgram == null) return;
        if (mDetailPopup == null)
            mDetailPopup = new LiveProgramDetailPopup(requireActivity(), this, this, Utils.convertDpToPixel(requireContext(), 600), new EmptyResponse(getLifecycle()) {
                @Override
                public void onResponse() {
                    if (!isActive()) return;
                    switchChannel(mSelectedProgram.getChannelId());
                }
            });
        mDetailPopup.setContent(mSelectedProgram, (ProgramGridCell) mSelectedProgramView);
        mDetailPopup.show(tvGuideBinding.guideTitle, 0, tvGuideBinding.guideTitle.getTop() - 10);

    }

    private Animation.AnimationListener hideAnimationListener = new Animation.AnimationListener() {
        @Override
        public void onAnimationStart(Animation animation) {
        }

        @Override
        public void onAnimationEnd(Animation animation) {
            binding.topPanel.setVisibility(View.GONE);
        }

        @Override
        public void onAnimationRepeat(Animation animation) {
        }
    };

    private Animation.AnimationListener showAnimationListener = new Animation.AnimationListener() {
        @Override
        public void onAnimationStart(Animation animation) {
        }

        @Override
        public void onAnimationEnd(Animation animation) {
            binding.topPanel.setVisibility(View.VISIBLE);
        }

        @Override
        public void onAnimationRepeat(Animation animation) {
        }
    };

    /** The channels button (or Down while a channel plays): the person's recent channels. */
    public void showQuickChannelChanger() {
        if (mRecentChannels == null || mGuideVisible) return;
        hide();
        leanbackOverlayFragment.setShouldShowOverlay(false);
        leanbackOverlayFragment.hideOverlay();
        mRecentChannels.show();
        updateSkipUi();
    }

    public void showChapterSelector() {
        showChapterPanel();
        mHandler.postDelayed(() -> {
            if (!getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) return;

            int ndx = getCurrentChapterIndex(playbackControllerContainer.getValue().getPlaybackController().getCurrentlyPlayingItem(), playbackControllerContainer.getValue().getPlaybackController().getCurrentPosition() * 10000);
            if (ndx > 0) {
                mPopupRowPresenter.setPosition(ndx);
            }
            mPopupPanelVisible = true;
        }, 500);
    }

    public void showCastSelector() {
        prepareCastAdapter();
        showChapterPanel();
        mHandler.postDelayed(() -> {
            if (!getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) return;
            mPopupPanelVisible = true;
        }, 500);
    }

    private int getCurrentChapterIndex(BaseItemDto item, long pos) {
        int ndx = 0;
        Timber.d("*** looking for chapter at pos: %d", pos);
        if (item.getChapters() != null) {
            for (ChapterInfo chapter : item.getChapters()) {
                Timber.d("*** chapter %d has pos: %d", ndx, chapter.getStartPositionTicks());
                if (chapter.getStartPositionTicks() > pos) return ndx - 1;
                ndx++;
            }
        }
        return ndx - 1;
    }

    public void toggleRecording(BaseItemDto item) {
        final BaseItemDto program = item.getCurrentProgram();

        // Stayed on the channel past the end of the programme: act on the one that is on now
        if (program != null && ProgramOnNowKt.hasEnded(program.getEndDate(), LocalDateTime.now())) {
            CustomPlaybackOverlayFragmentHelperKt.withProgramOnNow(this, item.getId(), this::toggleProgramRecording);
        } else {
            toggleProgramRecording(program);
        }
    }

    private void toggleProgramRecording(BaseItemDto program) {
        if (program != null) {
            if (program.getTimerId() != null) {
                // cancel
                if (program.getSeriesTimerId() != null) {
                    new AlertDialog.Builder(requireContext())
                            .setTitle(R.string.lbl_cancel_recording)
                            .setMessage(R.string.msg_cancel_entire_series)
                            .setPositiveButton(R.string.lbl_cancel_series, (dialog, which) -> cancelRecording(program, true))
                            .setNegativeButton(R.string.just_one, (dialog, which) -> cancelRecording(program, false))
                            .show();
                } else {
                    new AlertDialog.Builder(requireContext())
                            .setTitle(R.string.lbl_cancel_recording)
                            .setPositiveButton(R.string.lbl_yes, (dialog, which) -> cancelRecording(program, false))
                            .setNegativeButton(R.string.lbl_no, null)
                            .show();
                }
            } else {
                if (Utils.isTrue(program.isSeries())) {
                    new AlertDialog.Builder(requireContext())
                            .setTitle(R.string.lbl_record_series)
                            .setMessage(R.string.msg_record_entire_series)
                            .setPositiveButton(R.string.lbl_record_series, (dialog, which) -> CustomPlaybackOverlayFragmentHelperKt.recordProgram(this, program, true))
                            .setNegativeButton(R.string.lbl_just_this_once, (dialog, which) -> CustomPlaybackOverlayFragmentHelperKt.recordProgram(this, program, false))
                            .show();
                } else {
                    CustomPlaybackOverlayFragmentHelperKt.recordProgram(this, program, false);
                }
            }
        }
    }

    private void cancelRecording(BaseItemDto program, boolean series) {
        if (program != null) {
            if (series) {
                CustomPlaybackOverlayFragmentHelperKt.cancelSeriesTimer(this, program.getSeriesTimerId());
            } else {
                CustomPlaybackOverlayFragmentHelperKt.cancelTimer(this, program.getTimerId());
            }
        }
    }

    public void setCurrentTime(long time) {
        binding.skipOverlay.setCurrentPositionMs(time);
        if (leanbackOverlayFragment != null)
            leanbackOverlayFragment.updateCurrentPosition();
    }

    public void setSecondaryTime(long time) {
    }

    /** A recording in progress on its way to where it was asked to play: [writtenMs] of it so far. */
    public void showCatchingUp(boolean show, long writtenMs) {
        if (binding == null) return;
        binding.catchingUp.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show && getContext() != null) binding.catchingUpText.setText(writtenMs > 0
                ? getString(R.string.msg_recording_catching_up, TimeUtils.formatMillis(writtenMs))
                : getString(R.string.lbl_loading_elipses));
    }

    public void setFadingEnabled(boolean value) {
        mFadeEnabled = value;
        if (mFadeEnabled) {
            startFadeTimer();
        } else {
            mHandler.removeCallbacks(mHideTask);
        }
    }

    public void setPlayPauseActionState(final int state) {
        leanbackOverlayFragment.updatePlayState();
    }

    public void updateDisplay() {
        BaseItemDto current = playbackControllerContainer.getValue().getPlaybackController().getCurrentlyPlayingItem();
        if (current != null && getContext() != null) {
            leanbackOverlayFragment.mediaInfoChanged();
            leanbackOverlayFragment.onFullyInitialized();
            leanbackOverlayFragment.recordingStateChanged();
            // set progress to match duration
            // set other information
            tvGuideBinding.guideCurrentTitle.setText(current.getName());

            // Update the title and subtitle
            if (current.getType() == BaseItemKind.EPISODE) {
                binding.itemTitle.setText(current.getSeriesName());
                binding.itemSubtitle.setText(BaseItemExtensionsKt.getDisplayName(current, requireContext()));
            } else {
                binding.itemTitle.setText(current.getName());
                binding.itemSubtitle.setText(current.getName());
            }
            // Show description on pause screen if enabled
            UserSettingPreferences userSettingPreferences = org.koin.java.KoinJavaComponent.get(UserSettingPreferences.class);
            boolean showDescription = userSettingPreferences.get(UserSettingPreferences.Companion.getShowDescriptionOnPause());
            String overview = current.getOverview();
            if (showDescription && overview != null && !overview.isEmpty()) {
                binding.itemDescription.setText(overview);
                binding.itemDescription.setVisibility(View.VISIBLE);
            } else {
                binding.itemDescription.setVisibility(View.GONE);
            }
            // Update the logo
            String imageUrl = imageHelper.getValue().getLogoImageUrl(current, 440);
            if (imageUrl != null) {
                binding.itemLogo.setVisibility(View.VISIBLE);
                binding.itemTitle.setVisibility(View.GONE);
                binding.itemLogo.setContentDescription(current.getName());
                binding.itemLogo.load(imageUrl, null, null, 1.0, 0);
                if (current.getType() != BaseItemKind.EPISODE) {
                    binding.itemSubtitle.setVisibility(View.GONE);
                }
            } else {
                binding.itemLogo.setVisibility(View.GONE);
                binding.itemTitle.setVisibility(View.VISIBLE);
                binding.itemSubtitle.setVisibility(View.VISIBLE);
            }

            if (playbackControllerContainer.getValue().getPlaybackController().isLiveTv()) {
                scheduleLivePrewarm();
            } else {
                prepareChapterAdapter();
            }
        }
    }

    public void clearSkipOverlay() {
        binding.skipOverlay.setTargetPositionMs(null);
        binding.skipOverlay.setNextEpisodeTitle(null);
        binding.skipOverlay.setEpisodeEndPositionMs(null);
        binding.skipOverlay.setSegmentType(null);
        binding.skipOverlay.setOnPlayNext(null);
    }

    private void prepareChapterAdapter() {
        BaseItemDto item = playbackControllerContainer.getValue().getPlaybackController().getCurrentlyPlayingItem();
        List<ChapterInfo> chapters = item.getChapters();

        if (chapters != null && !chapters.isEmpty()) {
            // create chapter row for later use
            ItemRowAdapter chapterAdapter = new ItemRowAdapter(requireContext(), BaseItemExtensionsKt.buildChapterItems(item), new CardPresenter(true, 110), new MutableObjectAdapter<Row>());
            chapterAdapter.Retrieve();
            if (mChapterRow != null) mPopupRowAdapter.remove(mChapterRow);
            mChapterRow = new ListRow(new HeaderItem(requireContext().getString(R.string.chapters)), chapterAdapter);
            mPopupRowAdapter.add(mChapterRow);
        }

    }

    private void prepareCastAdapter() {
        BaseItemDto item = playbackControllerContainer.getValue().getPlaybackController().getCurrentlyPlayingItem();
        
        CustomPlaybackOverlayFragmentHelperKt.loadCastForItem(this, item, people -> {
            if (people != null && !people.isEmpty()) {
                ArrayObjectAdapter castAdapter = new ArrayObjectAdapter(new CardPresenter(true, 120));
                for (org.jellyfin.sdk.model.api.BaseItemPerson person : people) {
                    castAdapter.add(new BaseItemPersonBaseRowItem(person));
                }
                if (mChapterRow != null) mPopupRowAdapter.remove(mChapterRow);
                mChapterRow = new ListRow(new HeaderItem(requireContext().getString(R.string.lbl_cast)), castAdapter);
                mPopupRowAdapter.add(mChapterRow);
            }
            return null;
        });
    }

    public void closePlayer() {
        if (navigating) return;
        navigating = true;

        // Reset display mode before performing navigation so HDMI mode switch
        // occurs during the transition, not after. This prevents a black screen
        // from appearing post-navigation, possibly after the UI has already rendered,
        // which can look glitchy
        WindowManager.LayoutParams params = getActivity().getWindow().getAttributes();
        int currentModeId = params.preferredDisplayModeId;
        params.preferredDisplayModeId = 0;
        getActivity().getWindow().setAttributes(params);

        // actually perform the navigation
        performNavigation();
}

    private void performNavigation() {
        if (navigationRepository.getValue().getCanGoBack()) {
            navigationRepository.getValue().goBack();
        } else {
            navigationRepository.getValue().reset(Destinations.INSTANCE.getHome());
        }
    }

    /**
     * "Start from beginning" (server #867): the programme on now as a replay, in this player's
     * place, so Back from it goes where Back from here would.
     */
    public void startOver() {
        if (navigating) return;
        PlaybackController controller = playbackControllerContainer.getValue().getPlaybackController();
        BaseItemDto channel = controller != null ? controller.getCurrentlyPlayingItem() : null;
        org.jellyfin.androidtv.ui.navigation.Destination.Fragment destination = ReplayStartOver.destination(channel);
        if (destination == null) return;
        if (!ReplayStartOver.canStartOver(channel)) {
            Toast.makeText(requireContext(), R.string.replay_just_started, Toast.LENGTH_SHORT).show();
            return;
        }
        navigating = true;
        // The refresh rate back, as every way out of the player does
        WindowManager.LayoutParams params = requireActivity().getWindow().getAttributes();
        params.preferredDisplayModeId = 0;
        requireActivity().getWindow().setAttributes(params);
        // onStop ends the live playback (and its connection) as the replay opens
        navigationRepository.getValue().navigate(destination, true);
    }

    /** What opens in this player's place once its stop is handled ({@link #makeWay}). */
    @Nullable
    private Function1<Boolean, Unit> mNextPlayer;

    /**
     * Another title opens while this player is on screen ("play now" from a phone or the web):
     * stops what plays here, then calls [open] with true, to open the new player in this one's
     * place. Otherwise onStop's closePlayer() goes back from the new player as soon as it opens,
     * and the old stream is never stopped (its controller has been replaced by then). The new one
     * opens once the server has handled the stop, as for a channel switch; asked for again
     * meanwhile, the newest opens. A player already on its way out gives [open] false.
     */
    public void makeWay(@NonNull Function1<Boolean, Unit> open) {
        if (mNextPlayer != null) {
            mNextPlayer = open;
            return;
        }
        if (navigating) {
            open.invoke(false);
            return;
        }
        navigating = true;
        mNextPlayer = open;
        // The refresh rate back, as every way out of the player does
        WindowManager.LayoutParams params = requireActivity().getWindow().getAttributes();
        params.preferredDisplayModeId = 0;
        requireActivity().getWindow().setAttributes(params);

        PlaybackController controller = playbackControllerContainer.getValue().getPlaybackController();
        if (controller != null) controller.stop();
        reportingHelper.getValue().whenStopReported(this, () -> {
            if (controller != null) controller.endPlayback();
            mNextPlayer.invoke(true);
        });
    }

    public void showNextUp(@NonNull UUID id) {
        if (navigating) return;
        navigating = true;

        navigationRepository.getValue().navigate(Destinations.INSTANCE.nextUp(id), true);
    }

    public void showStillWatching(@NonNull UUID id) {
        if (navigating) return;
        navigating = true;

        navigationRepository.getValue().navigate(Destinations.INSTANCE.stillWatching(id), true);
    }

    @Override
    public void onDestroy() {
        seekAutoConfirmHandler.removeCallbacks(seekAutoConfirmRunnable);
        super.onDestroy();

        // Show system bars
        WindowCompat.setDecorFitsSystemWindows(requireActivity().getWindow(), true);
        WindowCompat.getInsetsController(requireActivity().getWindow(), requireActivity().getWindow().getDecorView()).show(WindowInsetsCompat.Type.systemBars());

        // Display mode reset now happens in closePlayer() before navigation
        // to ensure HDMI mode switch occurs during the transition, not after
    }

    public PlaybackController getPlaybackController() {
        return playbackControllerContainer.getValue().getPlaybackController();
    }
}
