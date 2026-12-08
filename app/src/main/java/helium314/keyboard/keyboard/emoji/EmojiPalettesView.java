/*
 * Copyright (C) 2013 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.keyboard.emoji;

import java.util.HashMap;
import java.util.Map;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import helium314.keyboard.event.HapticEvent;
import helium314.keyboard.keyboard.Key;
import helium314.keyboard.keyboard.Keyboard;
import helium314.keyboard.keyboard.KeyboardActionListener;
import helium314.keyboard.keyboard.KeyboardElement;
import helium314.keyboard.keyboard.KeyboardLayoutSet;
import helium314.keyboard.keyboard.KeyboardSwitcher;
import helium314.keyboard.keyboard.KeyboardView;
import helium314.keyboard.keyboard.MainKeyboardView;
import helium314.keyboard.keyboard.PointerTracker;
import helium314.keyboard.keyboard.internal.KeyDrawParams;
import helium314.keyboard.keyboard.internal.KeyVisualAttributes;
import helium314.keyboard.keyboard.internal.keyboard_parser.EmojiParserKt;
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode;
import helium314.keyboard.latin.AudioAndHapticFeedbackManager;
import helium314.keyboard.latin.R;
import helium314.keyboard.latin.RichInputMethodManager;
import helium314.keyboard.latin.RichInputMethodSubtype;
import helium314.keyboard.latin.SingleDictionaryFacilitator;
import helium314.keyboard.latin.common.ColorType;
import helium314.keyboard.latin.common.Colors;
import helium314.keyboard.latin.common.StringUtils;
import helium314.keyboard.latin.settings.Settings;
import helium314.keyboard.latin.settings.SettingsValues;
import helium314.keyboard.latin.utils.ResourceUtils;

import static helium314.keyboard.latin.common.Constants.NOT_A_COORDINATE;

/**
 * View class to implement Emoji palettes.
 * The Emoji keyboard consists of group of views layout/emoji_palettes_view.
 * <ol>
 * <li> Emoji category tabs.
 * <li> Delete button.
 * <li> Emoji keyboard pages that can be scrolled by swiping horizontally or by selecting a tab.
 * <li> Back to main keyboard button and enter button.
 * </ol>
 * Because of the above reasons, this class doesn't extend {@link KeyboardView}.
 */
public final class EmojiPalettesView extends LinearLayout
        implements View.OnClickListener, EmojiViewCallback {
    private static final class PagerViewHolder extends RecyclerView.ViewHolder {
        private long mCategoryId;

        private PagerViewHolder(View itemView) {
            super(itemView);
        }
    }

    private final class PagerAdapter extends RecyclerView.Adapter<PagerViewHolder> {
        private boolean mInitialized;
        private final Map<Integer, RecyclerView> mViews = new HashMap<>(mEmojiCategory.getShownCategories().size());

        private PagerAdapter(ViewPager2 pager) {
            setHasStableIds(true);
            pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
                @Override
                public void onPageSelected(int position) {
                    var categoryId = (int) getItemId(position);
                    setCurrentCategory(EmojiCategory.Category.getEntries().get(categoryId), false);
                    var recyclerView = mViews.get(position);
                    if (recyclerView != null) {
                        updateState(recyclerView, categoryId);
                    }
                }
            });
        }

        @Override
        public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
            recyclerView.setItemViewCacheSize(mEmojiCategory.getShownCategories().size());
        }

        @NonNull
        @Override
        public PagerViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            var view = LayoutInflater.from(parent.getContext()).inflate(R.layout.emoji_category_view, parent, false);
            var viewHolder = new PagerViewHolder(view);
            var emojiRecyclerView = getRecyclerView(view);

            emojiRecyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
                @Override
                public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                    super.onScrollStateChanged(recyclerView, newState);
                    // Ignore this message. Only want the actual page selected.
                }

                @Override
                public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                    updateState(recyclerView, viewHolder.mCategoryId);
                }
            });

            emojiRecyclerView.setPersistentDrawingCache(PERSISTENT_NO_CACHE);
            return viewHolder;
        }

        @Override
        public void onBindViewHolder(PagerViewHolder holder, int position) {
            holder.mCategoryId = getItemId(position);
            var recyclerView = getRecyclerView(holder.itemView);
            mViews.put(position, recyclerView);
            recyclerView.setAdapter(new EmojiPalettesAdapter(
                mEmojiCategory,
                EmojiCategory.Category.getEntries().get((int) holder.mCategoryId),
                EmojiPalettesView.this
            ));

            if (! mInitialized) {
                recyclerView.scrollToPosition(mEmojiCategory.getCurrentCategoryPageId());
                mInitialized = true;
            }
        }

        @Override
        public int getItemCount() {
            return mEmojiCategory.getShownCategories().size();
        }

        @Override
        public void onViewDetachedFromWindow(PagerViewHolder holder) {
            if (holder.mCategoryId == EmojiCategory.Category.RECENTS.ordinal()) {
                // Needs to save pending updates for recent keys when we get out of the recents
                // category because we don't want to move the recent emojis around while the user
                // is in the recents category.
                getRecentsKeyboard().flushPendingRecentKeys();
                getRecyclerView(holder.itemView).getAdapter().notifyDataSetChanged();
            }
        }

        @Override
        public long getItemId(int position) {
            return mEmojiCategory.getShownCategories().get(position).getCategory().ordinal();
        }

        private static RecyclerView getRecyclerView(View view) {
            return view.findViewById(R.id.emoji_keyboard_list);
        }

        private void updateState(@NonNull RecyclerView recyclerView, long categoryId) {
            if (categoryId != mEmojiCategory.getCurrentCategory().ordinal()) {
                return;
            }

            final int offset = recyclerView.computeVerticalScrollOffset();
            final int extent = recyclerView.computeVerticalScrollExtent();
            final int range = recyclerView.computeVerticalScrollRange();
            final float percentage = offset / (float) (range - extent);

            final int currentCategorySize = mEmojiCategory.getCurrentCategoryPageCount();
            final int a = (int) (percentage * currentCategorySize);
            final float b = percentage * currentCategorySize - a;
            mEmojiCategoryPageIndicatorView.setCategoryPageId(currentCategorySize, a, b);

            LinearLayoutManager layoutManager = (LinearLayoutManager) recyclerView.getLayoutManager();
            final int firstCompleteVisibleBoard = layoutManager.findFirstCompletelyVisibleItemPosition();
            final int firstVisibleBoard = layoutManager.findFirstVisibleItemPosition();
            mEmojiCategory.setCurrentCategoryPageId(
                    firstCompleteVisibleBoard > 0 ? firstCompleteVisibleBoard : firstVisibleBoard);
        }
    }

    private static SingleDictionaryFacilitator sDictionaryFacilitator;
    private static final float STICKER_ROW_FRACTION = 0.3f;
    private static final int STICKER_CONTEXT_LENGTH = 24;

    private boolean initialized = false;
    private final Colors mColors;
    private final EmojiLayoutParams mEmojiLayoutParams;
    private LinearLayout mTabStrip;
    private EmojiCategoryPageIndicatorView mEmojiCategoryPageIndicatorView;
    private KeyboardActionListener mKeyboardActionListener = KeyboardActionListener.EMPTY_LISTENER;
    private final EmojiCategory mEmojiCategory;
    private ViewPager2 mPager;
    // fork: Gboard-style Emoji Kitchen stickers above the emoji grid, shown after an emoji was typed
    private helium314.keyboard.keyboard.emoji.kitchen.KitchenStickerRow mStickers;
    private int mStickerRowHeight;
    // fork: the panel grows upward while scrolling through the emoji, like a bottom sheet
    private static final float EXPANDED_SCREEN_FRACTION = 0.62f;
    private static final int EXPAND_DURATION_MS = 180;
    private int mMaxExtraHeight;
    private int mExtraHeight;
    private boolean mExpanded;
    private android.animation.ValueAnimator mExpandAnimator;
    /** Extra height the app was last resized for, see getInsetsOverlap. */
    private int mAppExtraHeight;
    // dragging the panel: vertical gestures move the panel first, then scroll the emoji (pulling down: the reverse)
    private final int mTouchSlop = android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
    private final int mMinFlingVelocity = android.view.ViewConfiguration.get(getContext()).getScaledMinimumFlingVelocity();
    private final int mMaxFlingVelocity = android.view.ViewConfiguration.get(getContext()).getScaledMaximumFlingVelocity();
    private static final int GESTURE_NONE = 0, GESTURE_UNDECIDED = 1, GESTURE_VERTICAL = 2, GESTURE_OTHER = 3;
    private int mGesture = GESTURE_NONE;
    private float mDownRawX, mDownRawY, mLastRawY;
    private android.view.VelocityTracker mVelocityTracker;

    public EmojiPalettesView(final Context context, final AttributeSet attrs) {
        this(context, attrs, R.attr.emojiPalettesViewStyle);
    }

    public EmojiPalettesView(final Context context, final AttributeSet attrs, final int defStyle) {
        super(context, attrs, defStyle);
        mColors = Settings.getValues().mColors;
        final KeyboardLayoutSet.Builder builder = new KeyboardLayoutSet.Builder(context, null, null);
        final Resources res = context.getResources();
        mEmojiLayoutParams = new EmojiLayoutParams(res);
        builder.setSubtype(RichInputMethodSubtype.Companion.getEmojiSubtype());
        builder.setKeyboardGeometry(ResourceUtils.getKeyboardWidth(context, Settings.getValues()),
                mEmojiLayoutParams.getEmojiKeyboardHeight());
        final KeyboardLayoutSet layoutSet = builder.build();
        final TypedArray emojiPalettesViewAttr = context.obtainStyledAttributes(attrs,
                R.styleable.EmojiPalettesView, defStyle, R.style.EmojiPalettesView);
        mEmojiCategory = new EmojiCategory(context, layoutSet, emojiPalettesViewAttr);
        emojiPalettesViewAttr.recycle();
        setFitsSystemWindows(true);
    }

    @Override
    protected void onMeasure(final int widthMeasureSpec, final int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        final Resources res = getContext().getResources();
        // The main keyboard expands to the entire this {@link KeyboardView}.
        final int width = ResourceUtils.getKeyboardWidth(getContext(), Settings.getValues())
                + getPaddingLeft() + getPaddingRight();
        final int height = ResourceUtils.getSecondaryKeyboardHeight(res, Settings.getValues())
                + getPaddingTop() + getPaddingBottom() + mExtraHeight;
        mEmojiCategoryPageIndicatorView.mWidth = width;
        setMeasuredDimension(width, height);
    }

    private void addTab(LinearLayout host, EmojiCategory.Category category) {
        final ImageView iconView = new ImageView(getContext());
        mColors.setBackground(iconView, ColorType.STRIP_BACKGROUND);
        mColors.setColor(iconView, ColorType.EMOJI_CATEGORY);
        iconView.setScaleType(ImageView.ScaleType.CENTER);
        iconView.setImageResource(mEmojiCategory.getCategoryTabIcon(category));
        iconView.setContentDescription(mEmojiCategory.getAccessibilityDescription(category));
        iconView.setTag(category);
        host.addView(iconView);
        iconView.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        iconView.setOnClickListener(this);
        iconView.setOnTouchListener(this::onTabStripTouch); // fork: drag the tabs to move the panel
        if (category == EmojiCategory.Category.RECENTS) {
            iconView.setOnLongClickListener(v -> {
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this, HapticEvent.KEY_LONG_PRESS);
                clearRecentKeys();

                return true;
            });
        }
    }

    /** Shows stickers for the text currently before the cursor, e.g. after deleting an emoji. */
    public void refreshStickers() {
        if (mKeyboardActionListener == null) return;
        updateStickers(mKeyboardActionListener.getTextBeforeCursor(STICKER_CONTEXT_LENGTH));
    }

    /** Shows Emoji Kitchen stickers for the emoji at the end of [textBeforeCursor], or hides them if there are none. */
    private void updateStickers(final CharSequence textBeforeCursor) {
        if (mStickers == null) return;
        final boolean show = mStickers.showFor(textBeforeCursor, RecentEmojis.get());
        if ((mStickers.getVisibility() == VISIBLE) == show) return;
        mStickers.setVisibility(show ? VISIBLE : GONE);
        updatePagerHeight();
    }

    private void updatePagerHeight() {
        final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) mPager.getLayoutParams();
        final boolean stickers = mStickers != null && mStickers.getVisibility() == VISIBLE;
        lp.height = mEmojiLayoutParams.getEmojiKeyboardHeight() - (stickers ? mStickerRowHeight : 0) + mExtraHeight;
        mPager.setLayoutParams(lp);
    }

    @Override
    public boolean onInterceptTouchEvent(final MotionEvent ev) {
        return trackGesture(ev, true) || super.onInterceptTouchEvent(ev);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(final MotionEvent ev) {
        if (mGesture == GESTURE_VERTICAL) { trackGesture(ev, false); return true; }
        return super.onTouchEvent(ev);
    }

    /**
     * For touches on the emoji tab strip, which is not a child of this view: vertical drags move the panel.
     * Returns true once the gesture is a drag, and then also for its remaining events.
     */
    public boolean onTabStripTouch(final View tab, final MotionEvent ev) {
        if (mGesture == GESTURE_VERTICAL) { // also consumes the final up, so it is not a click
            trackGesture(ev, false);
            return true;
        }
        final boolean started = trackGesture(ev, true);
        if (started) {
            tab.setPressed(false);
            tab.cancelLongPress();
        }
        return started;
    }

    /**
     * Follows a gesture in screen coordinates (the panel moves under the finger). Returns true when it becomes a vertical
     * drag, which locks out horizontal swiping between categories until the finger is lifted.
     */
    private boolean trackGesture(final MotionEvent ev, final boolean detecting) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                stopSettling();
                mGesture = isOnBottomRow(ev) ? GESTURE_OTHER : GESTURE_UNDECIDED;
                mDownRawX = ev.getRawX();
                mDownRawY = mLastRawY = ev.getRawY();
                if (mVelocityTracker != null) mVelocityTracker.clear();
                else mVelocityTracker = android.view.VelocityTracker.obtain();
                addVelocity(ev);
                return false;
            }
            case MotionEvent.ACTION_MOVE -> {
                addVelocity(ev);
                if (mGesture == GESTURE_UNDECIDED) {
                    final float dx = Math.abs(ev.getRawX() - mDownRawX);
                    final float dy = Math.abs(ev.getRawY() - mDownRawY);
                    if (dx > mTouchSlop && dx > dy) mGesture = GESTURE_OTHER; // category swipe
                    else if (dy > mTouchSlop) {
                        mGesture = GESTURE_VERTICAL;
                        mLastRawY = ev.getRawY();
                        stopListScroll();
                        getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    return false;
                }
                if (mGesture == GESTURE_VERTICAL && !detecting) {
                    final int delta = Math.round(mLastRawY - ev.getRawY()); // > 0: finger goes up
                    mLastRawY -= delta;
                    dragBy(delta);
                }
                return false;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                final boolean wasDragging = mGesture == GESTURE_VERTICAL;
                mGesture = GESTURE_NONE;
                if (!wasDragging) return false;
                addVelocity(ev);
                mVelocityTracker.computeCurrentVelocity(1000, mMaxFlingVelocity);
                endDrag(ev.getActionMasked() == MotionEvent.ACTION_UP ? mVelocityTracker.getYVelocity() : 0);
                return false;
            }
        }
        return false;
    }

    private void addVelocity(final MotionEvent ev) {
        final MotionEvent screen = MotionEvent.obtain(ev);
        screen.setLocation(ev.getRawX(), ev.getRawY());
        mVelocityTracker.addMovement(screen);
        screen.recycle();
    }

    private boolean isOnBottomRow(final MotionEvent ev) {
        final View bottomRow = findViewById(R.id.bottom_row_keyboard);
        if (bottomRow == null || bottomRow.getVisibility() != VISIBLE) return false;
        final int[] location = new int[2];
        bottomRow.getLocationOnScreen(location);
        return ev.getRawY() >= location[1];
    }

    /** The emoji list of the category shown now. */
    private RecyclerView currentList() {
        if (mPager == null || !(mPager.getAdapter() instanceof PagerAdapter adapter)) return null;
        return adapter.mViews.get(mPager.getCurrentItem());
    }

    private void stopListScroll() {
        final RecyclerView list = currentList();
        if (list != null) list.stopScroll();
    }

    /** Moves the panel and the emoji by [delta] (> 0: finger up): the panel grows before the emoji scroll, and the emoji go back to the top before the panel shrinks. */
    private void dragBy(final int delta) {
        if (delta == 0) return;
        final RecyclerView list = currentList();
        if (delta > 0) {
            final int grow = Math.min(delta, mMaxExtraHeight - mExtraHeight);
            if (grow > 0) setExtraHeight(mExtraHeight + grow);
            if (delta > grow && list != null) list.scrollBy(0, delta - grow);
        } else {
            int rest = -delta;
            if (list != null && list.canScrollVertically(-1)) {
                final int before = list.computeVerticalScrollOffset();
                list.scrollBy(0, -rest);
                rest -= before - list.computeVerticalScrollOffset();
            }
            if (rest > 0 && mExtraHeight > 0) setExtraHeight(Math.max(0, mExtraHeight - rest));
        }
    }

    /** Settles the panel open or closed, or lets the emoji keep scrolling when it is already open. */
    private void endDrag(final float velocityY) {
        final boolean fling = Math.abs(velocityY) > mMinFlingVelocity;
        if (mExtraHeight > 0 && mExtraHeight < mMaxExtraHeight) {
            final boolean open = fling ? velocityY < 0 : mExtraHeight > mMaxExtraHeight / 2;
            setExpanded(open, true);
            return;
        }
        mExpanded = mExtraHeight > 0;
        final RecyclerView list = currentList();
        if (fling && list != null && !(velocityY > 0 && mExtraHeight == 0 && !list.canScrollVertically(-1)))
            list.fling(0, (int) -velocityY);
        updateAppHeight();
    }

    private void stopSettling() {
        if (mExpandAnimator != null) mExpandAnimator.cancel();
    }

    private void setExpanded(final boolean expanded, final boolean animate) {
        if (expanded && mMaxExtraHeight <= 0) return;
        mExpanded = expanded;
        if (mExpandAnimator != null) mExpandAnimator.cancel();
        final int target = expanded ? mMaxExtraHeight : 0;
        if (!animate || isAnimationsDisabled()) {
            mExpandAnimator = null;
            setExtraHeight(target);
            updateAppHeight();
            return;
        }
        final android.animation.ValueAnimator animator = android.animation.ValueAnimator.ofInt(mExtraHeight, target);
        animator.setDuration(Math.max(80, EXPAND_DURATION_MS * Math.abs(target - mExtraHeight) / Math.max(1, mMaxExtraHeight)));
        animator.setInterpolator(new android.view.animation.DecelerateInterpolator());
        animator.addUpdateListener(a -> setExtraHeight((int) a.getAnimatedValue()));
        animator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator a) {
                if (mExpandAnimator == a) mExpandAnimator = null;
                mExpanded = mExtraHeight > 0;
                if (mGesture != GESTURE_VERTICAL) updateAppHeight();
            }
        });
        mExpandAnimator = animator;
        animator.start();
    }

    private void setExtraHeight(final int extra) {
        if (extra == mExtraHeight) return;
        mExtraHeight = extra;
        updatePagerHeight();
        requestLayout();
    }

    /**
     * Height at the top of the panel that should not resize the app (yet). While the panel is dragged or settles it
     * covers the app, which is resized once at the end instead of on every frame.
     */
    public int getInsetsOverlap() {
        return mExtraHeight - mAppExtraHeight;
    }

    private void updateAppHeight() {
        if (mAppExtraHeight == mExtraHeight) return;
        mAppExtraHeight = mExtraHeight;
        requestLayout(); // recomputes the insets
    }

    private int computeMaxExtraHeight() {
        final SettingsValues sv = Settings.getValues();
        if (sv.mIsFloatingKeyboard) return 0;
        final Resources res = getResources();
        final int screenHeight = res.getDisplayMetrics().heightPixels;
        final int stripHeight = res.getDimensionPixelSize(R.dimen.config_suggestions_strip_height);
        final int panelHeight = ResourceUtils.getSecondaryKeyboardHeight(res, sv) + stripHeight;
        final int extra = (int) (screenHeight * EXPANDED_SCREEN_FRACTION) - panelHeight;
        // not worth it for less than about two rows of emoji (e.g. in landscape)
        return extra < mEmojiLayoutParams.getEmojiKeyboardHeight() / 3 ? 0 : extra;
    }

    @SuppressLint("ClickableViewAccessibility")
    public void initialize() { // needs to be delayed for access to EmojiTabStrip, which is not a child of this view
        if (initialized) return;
        mEmojiCategory.initialize();
        mTabStrip = (LinearLayout) KeyboardSwitcher.getInstance().getEmojiTabStrip();
        if (Settings.getValues().isSecondaryStripVisible()) {
            for (EmojiCategory.CategoryProperties properties : mEmojiCategory.getShownCategories()) {
                addTab(mTabStrip, properties.getCategory());
            }
        }

        mPager = findViewById(R.id.emoji_pager);
        mPager.setAdapter(new PagerAdapter(mPager));
        mEmojiLayoutParams.setEmojiListProperties(mPager);
        mStickers = new helium314.keyboard.keyboard.emoji.kitchen.KitchenStickerRow(getContext());
        mStickers.setVisibility(GONE);
        mStickerRowHeight = (int) (mEmojiLayoutParams.getEmojiKeyboardHeight() * STICKER_ROW_FRACTION);
        addView(mStickers, indexOfChild(mPager), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, mStickerRowHeight));
        mEmojiCategoryPageIndicatorView = findViewById(R.id.emoji_category_page_id_view);
        mEmojiLayoutParams.setCategoryPageIdViewProperties(mEmojiCategoryPageIndicatorView);
        setCurrentCategory(mEmojiCategory.getCurrentCategory(), true);
        mEmojiCategoryPageIndicatorView.setColors(mColors.get(ColorType.EMOJI_CATEGORY_SELECTED), mColors.get(ColorType.STRIP_BACKGROUND));
        initialized = true;
    }

    /**
     * Called from {@link EmojiPageKeyboardView} through {@link android.view.View.OnClickListener}
     * interface to handle non-canceled touch-up events from View-based elements such as the space
     * bar.
     */
    @Override
    public void onClick(View v) {
        final Object tag = v.getTag();
        if (tag instanceof EmojiCategory.Category category) {
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this, HapticEvent.KEY_PRESS);
            if (category != mEmojiCategory.getCurrentCategory()) {
                setCurrentCategory(category, false);
                updateEmojiCategoryPageIdView();
            }
        }
    }

    /**
     * Called from {@link EmojiPageKeyboardView} through {@link EmojiViewCallback}
     * interface to handle touch events from non-View-based elements such as Emoji buttons.
     */
    @Override
    public void onPressKey(final Key key) {
        final int code = key.getCode();
        mKeyboardActionListener.onPressKey(code, 0, 1, HapticEvent.KEY_PRESS);
    }

    /**
     * Called from {@link EmojiPageKeyboardView} through {@link EmojiViewCallback}
     * interface to handle touch events from non-View-based elements such as Emoji buttons.
     * This may be called without any prior call to {@link EmojiViewCallback#onPressKey(Key)}.
     */
    @Override
    public void onReleaseKey(final Key key) {
        addRecentKey(key);
        final int code = key.getCode();
        final CharSequence before = mKeyboardActionListener.getTextBeforeCursor(STICKER_CONTEXT_LENGTH);
        final String typed = code == KeyCode.MULTIPLE_CODE_POINTS ? key.getOutputText()
                : code > 0 ? StringUtils.newSingleCodePointString(code) : null;
        if (typed != null) updateStickers(before == null ? typed : before + typed);
        if (code == KeyCode.MULTIPLE_CODE_POINTS) {
            // todo: when we enter some emoticons, e.g. :-D, inline emoji search is triggered and emoji view is closed
            //  (one more instance of "emoji search should recognize emoticons", but in this case could be fixed in other ways)
            mKeyboardActionListener.onTextInput(key.getOutputText());
        } else if (code != KeyCode.UNSPECIFIED) {
            mKeyboardActionListener.onCodeInput(code, NOT_A_COORDINATE, NOT_A_COORDINATE, false);
        }
        mKeyboardActionListener.onReleaseKey(code, false);
        if (Settings.getValues().mAlphaAfterEmojiInEmojiView)
            mKeyboardActionListener.onCodeInput(KeyCode.ALPHA, NOT_A_COORDINATE, NOT_A_COORDINATE, false);
    }

    @Override
    public void onRemoveRecentsKey(Key key)
    {
        getRecentsKeyboard().removeRecentsKey(key);
    }

    private void clearRecentKeys() {
        if (RecentEmojis.get().isEmpty()) return;
        RecentEmojis.clear();
        getRecentsKeyboard().removeAllKeys();
        mPager.getAdapter().notifyItemChanged(mEmojiCategory.getRecentTabId());
        KeyboardSwitcher.getInstance().showToast(getResources().getString(R.string.recent_emojis_cleared), true);
    }

    @Override
    public String getDescription(String emoji) {
        if (sDictionaryFacilitator == null) {
            return null;
        }

        var wordProperty = sDictionaryFacilitator.getWordProperty(EmojiParserKt.getEmojiNeutralVersion(emoji));
        if (wordProperty == null || ! wordProperty.mHasShortcuts) {
            return null;
        }

        return wordProperty.mShortcutTargets.get(0).mWord;
    }

    public void setHardwareAcceleratedDrawingEnabled(final boolean enabled) {
        if (!enabled) return;
        // TODO: Should use LAYER_TYPE_SOFTWARE when hardware acceleration is off?
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    public void startEmojiPalettes(final KeyVisualAttributes keyVisualAttr,
               final EditorInfo editorInfo, final KeyboardActionListener keyboardActionListener) {
        initialize();

        setupBottomRowKeyboard(editorInfo, keyboardActionListener);
        mStickers.setup(editorInfo, keyboardActionListener);
        final KeyDrawParams params = new KeyDrawParams();
        params.updateParams(mEmojiLayoutParams.getBottomRowKeyboardHeight(), keyVisualAttr);
        new EmojiLayoutParams(getResources()).setEmojiListProperties(mPager); // necessary when floating
        mStickers.setVisibility(GONE); // pager height was just reset
        mMaxExtraHeight = computeMaxExtraHeight();
        setExpanded(false, false);
        // fitsSystemWindows padding (navigation bar) was only applied once the insets changed, e.g. after expanding
        androidx.core.view.ViewCompat.requestApplyInsets(this);
        updateStickers(keyboardActionListener.getTextBeforeCursor(STICKER_CONTEXT_LENGTH));
        mEmojiCategory.reloadRecents(); // in case recents changed from outside emoji keyboards
        setupSidePadding();
        initDictionaryFacilitator();
    }

    private void addRecentKey(Key key) {
        if (Settings.getValues().mIncognitoModeEnabled) {
            // We do not want to log recent keys while being in incognito
            return;
        }
        if (mEmojiCategory.isInRecentTab()) {
            getRecentsKeyboard().addPendingKey(key);
            return;
        }
        getRecentsKeyboard().addKeyFirst(key);
        mPager.getAdapter().notifyItemChanged(mEmojiCategory.getRecentTabId());
    }

    private void setupBottomRowKeyboard(EditorInfo editorInfo, KeyboardActionListener keyboardActionListener) {
        MainKeyboardView keyboardView = findViewById(R.id.bottom_row_keyboard);
        keyboardView.setKeyboardActionListener(keyboardActionListener);
        PointerTracker.switchTo(keyboardView);
        KeyboardLayoutSet kls = KeyboardLayoutSet.Builder.Companion.buildEmojiClipBottomRow(getContext(), editorInfo);
        Keyboard keyboard = kls.getKeyboard(KeyboardElement.EMOJI_BOTTOM_ROW);
        keyboardView.setKeyboard(keyboard);
    }

    private void setupSidePadding() {
        final SettingsValues sv = Settings.getValues();
        final int keyboardWidth = ResourceUtils.getKeyboardWidth(getContext(), sv);
        final TypedArray keyboardAttr = getContext().obtainStyledAttributes(
                null, R.styleable.Keyboard, R.attr.keyboardStyle, R.style.Keyboard);
        final float leftPadding = keyboardAttr.getFraction(R.styleable.Keyboard_keyboardLeftPadding,
                keyboardWidth, keyboardWidth, 0f) * sv.mSidePaddingScale;
        final float rightPadding =  keyboardAttr.getFraction(R.styleable.Keyboard_keyboardRightPadding,
                keyboardWidth, keyboardWidth, 0f) * sv.mSidePaddingScale;
        keyboardAttr.recycle();
        mPager.setPadding(
                (int) leftPadding,
                mPager.getPaddingTop(),
                (int) rightPadding,
                mPager.getPaddingBottom()
        );
        mEmojiCategoryPageIndicatorView.setPadding(
                (int) leftPadding,
                mEmojiCategoryPageIndicatorView.getPaddingTop(),
                (int) rightPadding,
                mEmojiCategoryPageIndicatorView.getPaddingBottom()
        );
        // setting width does not do anything, so we have some workaround in EmojiCategoryPageIndicatorView
    }

    public void stopEmojiPalettes() {
        if (!initialized) return;
        setExpanded(false, false);
        getRecentsKeyboard().flushPendingRecentKeys();
    }

    private DynamicGridKeyboard getRecentsKeyboard() {
        return mEmojiCategory.getKeyboard(EmojiCategory.Category.RECENTS, 0);
    }

    public void setKeyboardActionListener(final KeyboardActionListener listener) {
        mKeyboardActionListener = listener;
    }

    private void updateEmojiCategoryPageIdView() {
        if (mEmojiCategoryPageIndicatorView == null) {
            return;
        }
        mEmojiCategoryPageIndicatorView.setCategoryPageId(
                mEmojiCategory.getCurrentCategoryPageCount(),
                mEmojiCategory.getCurrentCategoryPageId(), 0.0f);
    }

    private void setCurrentCategory(EmojiCategory.Category category, boolean initial) {
        EmojiCategory.Category oldCategory = mEmojiCategory.getCurrentCategory();
        if (initial || oldCategory != category) {
            mEmojiCategory.setCurrentCategory(category);

            if (mPager.getScrollState() != ViewPager2.SCROLL_STATE_DRAGGING) {
                // Not swiping
                mPager.setCurrentItem(mEmojiCategory.getTabIdFromCategoryId(
                                mEmojiCategory.getCurrentCategory()), ! initial && ! isAnimationsDisabled());
            }

            if (Settings.getValues().isSecondaryStripVisible()) {
                View old = mTabStrip.findViewWithTag(oldCategory);
                View current = mTabStrip.findViewWithTag(category);

                if (old instanceof ImageView)
                    Settings.getValues().mColors.setColor((ImageView) old, ColorType.EMOJI_CATEGORY);
                if (current instanceof ImageView)
                    Settings.getValues().mColors.setColor((ImageView) current, ColorType.EMOJI_CATEGORY_SELECTED);
            }
        }
    }

    private boolean isAnimationsDisabled() {
        return android.provider.Settings.Global.getFloat(getContext().getContentResolver(),
                                                         android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f) == 0.0f;
    }

    public void clearKeyboardCache() {
        if (!initialized) {
            return;
        }

        mEmojiCategory.clearKeyboardCache();
        mPager.getAdapter().notifyDataSetChanged();
        closeDictionaryFacilitator();
    }

    private void initDictionaryFacilitator() {
        if (Settings.getValues().mShowEmojiDescriptions) {
            var locale = RichInputMethodManager.getInstance().getCurrentSubtype().getLocale();
            if (sDictionaryFacilitator == null || ! sDictionaryFacilitator.isForLocale(locale)) {
                closeDictionaryFacilitator();
                sDictionaryFacilitator = EmojiSearchActivity.createEmojiDictFacilitatorForCurrentSettings(getContext());
            }
        } else {
            closeDictionaryFacilitator();
        }
    }

    public static void closeDictionaryFacilitator() {
        if (sDictionaryFacilitator != null) {
            sDictionaryFacilitator.closeDictionaries();
            sDictionaryFacilitator = null;
        }
    }
}
