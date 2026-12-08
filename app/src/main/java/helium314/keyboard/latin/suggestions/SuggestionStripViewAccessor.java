/*
 * Copyright (C) 2014 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin.suggestions;

/**
 * An object that gives basic control of a suggestion strip and some info on it.
 */
public interface SuggestionStripViewAccessor {
    void setNeutralSuggestionStrip();
    void setSuggestions(final SuggestedWords suggestedWords);
    void showSuggestionStrip();

    // fork: Chinese candidate bar and its expanded grid
    /** Shows [view] in the suggestion strip instead of suggestions. */
    default void setCustomStripView(android.view.View view) {}
    /** The frame that holds the keyboard, for panels that temporarily cover it, or null. */
    default android.view.ViewGroup getKeyboardFrame() { return null; }
    /** Picks [info] as if it was tapped in the suggestion strip. */
    default void pickSuggestion(SuggestedWordInfo info) {}
}
