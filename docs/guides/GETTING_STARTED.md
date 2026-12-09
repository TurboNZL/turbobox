# Getting started

TurboBox keeps web pages running in the background: they keep going with the screen off, they can use your phone's microphone, and up to four can run at once (more, temporarily, for a workflow).

## Install
1. Open the [latest release](https://github.com/TurboNZL/turbobox/releases/latest) on the phone and download `turbobox-<version>-android.apk`.
2. Allow "install unknown apps" for your browser when Android asks, then open the file.
3. Open TurboBox and allow the **microphone** and **notifications** when it asks. Notifications matter: the notification is how Android lets
   a page keep running in the background, and it carries Mute and Close.

The app updates itself: Settings > App updates > Check for updates.

Settings has two tabs. **Settings** holds the app itself (appearance, standby, sound, recording, captions, privacy, updates). **Page settings** holds what belongs to pages: *Defaults for new pages* (what a page starts with when you pin it or open it from "Open a page": size, zoom, mobile or desktop, recording, microphone and camera, what happens when it closes; pages you already have keep their own settings), ad blocking, the top bar, the Mini window buttons and how pages sit on screen. Under **Appearance** you choose **Material 3 Expressive** (the default: tonal surfaces, big rounded shapes, springy motion) or **Liquid glass** (see-through panes over a soft gradient; the page behind a sheet is blurred where the phone allows it).

## Pin a page
On the home screen tap **Pin a page**, type a name and the address (`example.com/page` is enough, `https://` is added). Choose how it records (follow
the default, always, never) for a page you always want to be able to rewind. A pinned page is one tap from the home screen. There is no limit on how many
you pin; **hold a tile and drag it** to move it: the other tiles slide out of the way and it settles where you let go (hold without moving opens the tile's menu).

A tile shows the page's own icon (found when you pin it, and updated whenever the page reports one; a letter until then).

## Profiles
A profile is a separate identity inside the app: its own pinned pages, its own sign-ins (cookies and storage live in a WebView profile of their own, so signing in to a site in one profile does not sign you in in another). The app's Settings are the same for every profile; a pinned page's own settings, like its volume and zoom, belong to the page. On the home screen the chips under the title switch profile and show only its pages; **All** shows every page, **+** adds a profile, and a long press on a chip renames or removes it (removing deletes its pages and sign-ins). Choose a page's profile when you pin or edit it. A profile can have a **password** (long-press its chip > Set a password; any profile, the Default one too). Until it is unlocked its pages are hidden on the home screen, in the Running list and in the launcher shortcuts, and opening one from a shortcut sends you to unlock it first. It locks again when TurboBox is restarted, after you leave the app for two minutes, or with *Lock now*. Only a salted hash is stored; a forgotten password cannot be recovered (removing the profile is the way out). It hides the pages and does not encrypt their saved sign-ins. Workflows still run on a locked profile's pages. The profile you were viewing is remembered between launches.

Pages already pinned belong to the **Default** profile, which keeps everything as it was. Separate sign-ins need a reasonably recent Android System WebView; on an older one profiles still separate pages and settings but share sign-ins (the app says so). Settings > **Site data** lists every site that holds a sign-in or stored data in TurboBox's browser, each with a button to clear it (Android cannot list this itself, so sites appear once a page has opened them).

**Open a page** (the tile next to *Pin a page*) opens an address without pinning it. It is **incognito** by default: its own cookies and storage (a separate WebView profile, so your signed-in pages are untouched), no recording, and everything is deleted when you close it. Switch Incognito off for a plain unpinned page. Needs a reasonably recent Android System WebView; otherwise the page opens without the incognito part and says so. Desktop or mobile site is chosen per page, for pinned pages in their page settings.

Long-press a tile for: Edit, **Page settings** (volume, zoom, aspect ratio, desktop or mobile site, microphone and camera, recording: the same settings as on the session screen, without opening the page), **Add an icon to the home screen** (the launcher puts the page next to your other apps), Remove. The first four pins are
also in the long-press menu of the TurboBox icon.

## Open it
Tap the tile. Tap more tiles to open more pages (up to four); the tabs at the top switch between them, and switching tabs does not pause the page you leave. A fifth page asks which to replace. With one page open it is simply its name; the letters appear (as `A | Name`, in the order the pages were opened) once there are two. A workflow that needs a page while four are open gets a temporary extra tab that goes away when the workflow is done.

**Split** puts several pages on screen at once: with it on, tap tabs to choose which pages share the screen (two, three or four; the highlighted tab is the one the bar acts on, tap it again to take it out). **Drag the dividers** between the pages to resize them; they stay where you leave them (Settings > *Reset split dividers* puts them back in the middle). A page held to a shape (a forced aspect ratio, or a video in full screen) takes only the room that shape needs and the other pages grow into the rest instead of black bars; Settings > *Let other pages use the empty space* turns that off. Or turn on Settings > *Split uses your own layout* and place each page yourself in *Your own split layout* (drag to move, drag the corner to resize; pages may overlap). It is separate from the Mini window's layout. Sites show their desktop layout by default; Settings on a page has a **Mobile site** switch if you want the phone layout.

The bar acts on the page that is in front:
- **Close** closes the page straight away. **Mute** switches your outgoing audio off in a way the page cannot undo; it turns red while it is on.
- **Volumes** sets each page's volume. A tick marks 100%. Past it the slider turns amber with a ↓ because a boosted page turns the *other* pages down instead of changing their sliders.
- **Timer** closes the page after a delay, or at a clock time (tonight's 03:30).
- **Settings**: a ‹ › box at the top to go back and forward in the page's history, privacy switches for the microphone and camera, microphone, echo cancellation, microphone volume with a record-and-play-back test, page volume (one gain for everything the page plays), brightness (a dark veil over the whole app, menus included), page zoom, **top bar floats over the page** (the bar draws on top instead of pushing the page down), **size while a workflow records**, the **workflows** the page takes part in, **aspect ratio** (fit the page into a 16:9, 4:3, 21:9, 1:1, 9:16 or 3:2 box, kept with the pin), page info. The sheet keeps a free strip on its right edge: rest your finger there to scroll.
- **Rec** starts or stops the recording buffer. Every recording gets live captions (Settings can turn that off). **Pause and record** / **Back** pause a page for you and catch you up later: see [RECORDING_BUFFER](RECORDING_BUFFER.md).
- **Mini** shrinks the page into a small floating window (it also happens by itself when you press Home on Android 12 or newer). The page is laid out to fit the window, including when you rotate the phone. A visible window makes Android much less likely to unload the app. The window has buttons for the page in front: play / pause, the microphone (mute / unmute, the same as the notification's), and jump forward or back 10 seconds (Android shows three at most on most phones, in that order; the page's main video is the one that is playing, else the biggest on screen). Entering or resizing the window keeps a long feed where it was instead of scrolling it a few posts. While **Split** is on, the Mini window shows the pages you split, laid out like the split view, side by side, stacked, or in **your own layout** (Settings > *Your own Mini layout*: a box the shape of the window where you drag each page where it should go and drag its corner to resize it; page 1 is at the back, page 4 in front). Choose the layout in Settings > *Mini window while Split is on*, or with a long press on **Mini**. Without Split it shows the page in front, and a page held to a shape makes the window that shape.
- A video's own **full screen** button works (a video site's player): the video fills that page's area, not the whole phone; Back leaves it.
- **Hide bar** puts the bar across the top away: the page gets the whole screen and a small round button you can drag stays over it. Tap the button to bring the bar back.

Leaving the screen never pauses a page. The notification says what is running (`A | Name [muted] [recording] [hangs up in 42 min]`) and has **Mute** and **Close all**; tap it to come back. When nothing is running, Standby shows a quiet, minimised notification in its own *Standby* channel: switch that channel off in Android's notification settings to hide it while Standby keeps working.

## Keep it alive with the screen off
- Videos keep playing with the screen off: the page is told it is visible and is kept on a private display of the app's own. Settings > *Keep video playing with the screen off* turns that off. A video that is full screen when the screen goes off goes back into the page so it keeps playing, and full screen is asked for again when you return; if the phone refuses, the video just keeps playing in the page and you can tap its full screen button.
- Settings > Debugging > **Check what a page sees** opens a page served by the phone itself that lists the request headers a site would receive and what its script can read (touch, screen, media queries, connection type). **Hide the touch screen from pages** (off by default) makes desktop pages report no touch screen, for sites that tell phones from desktops by more than the user agent.
- **Stop TurboBox** (bottom of Settings, with a confirmation) closes every page, cancels the workflow alarms and ends the app's process. It stays off until you open TurboBox yourself.
- Live streams that stitch their ads into the stream itself: with ad blocking on, TurboBox asks for a clean copy of the stream when it sees an ad break, and cuts the ad pieces out when there is none. It cannot work when the site has changed how it does this; Settings > Ad blocking shows the rules loaded.
- Settings > **Staying alive with the screen off** > Allow: lets TurboBox ignore battery optimisation, so Android does not stop a page after some hours.
- Some phones (Xiaomi, Huawei, Samsung "sleeping apps", OnePlus) have their own app-killing settings. If a page stops after a while, set TurboBox to "no restrictions" there too (dontkillmyapp.com lists the steps per brand).

## Workflows and Standby
A [workflow](WORKFLOWS.md) can start by itself at a time you set. For one that uses the microphone while the phone is locked, turn **Standby** on in Settings: it
keeps TurboBox ready in the background (one small notification, almost no battery), which is what Android requires before it lets an app use the microphone
from the background. Also allow **exact alarms** (Settings shows a button) so a workflow starts on time and not minutes late.
