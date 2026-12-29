package com.reel.tv.data

/**
 * Some releases have the translation of the foreign parts drawn into the picture itself. The TV won't let the app look at
 * the picture, but the video's own subtitles give it away: made for that very picture, they leave out what's already
 * written there. A foreign line is due and they've nothing to say: it's in the picture, and ours would be a second copy.
 */
class InPicture(known: Boolean = false) {
    /** Foreign lines are in the picture. */
    var yes = known
        private set
    private var silent = 0  // foreign lines running that the file's own subtitles had nothing for
    private var said = 0    // and running that they did

    /** A foreign line has been and gone; [spoke] if the file's own subtitles had words for it. */
    fun line(spoke: Boolean) {
        if (spoke) { said++; silent = 0; if (said >= 2) yes = false }
        else { silent++; said = 0; if (silent >= 2) yes = true }
    }
}
