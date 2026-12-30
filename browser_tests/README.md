# Peergos web-ui browser tests

## Java tests (current)

Direct drivers, no third party libraries and no downloaded browser drivers. Run one engine:

```
cd browser_tests
java -cp ../server/Peergos.jar Suite.java firefox     # or chromium, brave, webkit, safari
```

CI runs the matrix: firefox on linux, windows and macos; chromium on linux and windows; brave and
webkitgtk on linux; safari on macos.

Brave is chromium underneath, so chromedriver drives it once pointed at the brave executable with
`BRAVE=`. It is worth its own job for what is brave specific - the shields defaults, which can
affect storage and service workers - rather than for the engine.

Each run starts its own Peergos server on a free port with its own PEERGOS_PATH, uploads its own
fixtures, and stops the server afterwards. Nothing touches another Peergos on the machine.

- `HEADLESS=0` to watch it. Neither WebKitGTK nor safari has a headless mode: webkitgtk needs a
  real display or xvfb, which the launcher uses when it is installed, and safari always needs a
  ui session.
- `FIREFOX`, `CHROMIUM`, `CHROMEDRIVER`, `WEBKITWEBDRIVER` override binary locations.
- `-Dfixture.size=` and `-Dlatency.ms=` tune the download test.

Drivers: Firefox needs none, it is driven over marionette which is built in. Chromium needs
`chromedriver` and WebKitGTK needs `WebKitWebDriver` (`apt install webkit2gtk-driver`), both from
the distro so they stay version matched to their browser.

Single file source programs, so there is no build step - `java` compiles them on the fly and
`../server/Peergos.jar` supplies the json parser.

## Coverage

Covered: sign in and reach the drive, a folder or a zip that answers after another folder was opened, or a new folder, a new file or a rename done in it by then, leaving the drive where it is, change the password of an account with an authenticator app, an SLH-DSA identity made at sign up and an Ed25519 one replaced by it at sign in, with the page never held for more than 250ms at a time meanwhile, a session kept signed in from before its identity was replaced asking to sign in again, upload a file, upload a group of files in one go, upload a
folder with a nested subfolder, upload files of which one is gone from the disk since it was picked, drop a folder of which a file and a sub-folder can't be read, render a pdf in the pdf app, a text file closed before its editor is up leaving nothing in the next one's, a pdf closed as early not saved over by the next one's Save, a markdown page closed while it is read or left by Back leaving the next one alone, the same file opening again after Back, follow markdown links to a sibling
and into a subdirectory, render html with links and images from both its own directory and a
subdirectory, two concurrent downloads, download a folder as a zip (also from the selection bar, by real clicks), search a nested folder by name and end the search by closing its dialog, the drive held still under a finger and the wheel behind the search dialog and a phone's navigation panel, the sidebar's rows moved, taken off and put back with a mouse, the keyboard and a finger, an app added to it, and the arrangement kept in the account, a spinner while Custom Apps is slow to open, from a moment after the click until its page is in, and down with the reason when its lookup fails, move a file that has a secret link, and a folder whose file has one, by cut and paste, open a file with one real tap of a finger or a pen in the grid and the list while a press and hold still picks, a name tapped in the list while picking adds to the pick, a tap that closes a file's menu opens nothing and a mouse still double clicks, the picture viewer's zoom, swipe and Details, the browser's Back from it, what it says of a file it can't show or read, and a picture that comes in late, a file's menu from the keyboard (arrows, Home and End, Escape and Tab back to its button, Enter and Space pick, and the share dialog's spinner down when its read fails), download a calendar event
as .ics, a calendar entry a friend shared drawn as a tile in the news feed, a shared file drawn as a tile by an installed app that is refused everything but that file and its own assets, the launcher with two dozen apps over a slow network showing every tile and icon, one kept in a folder under its assets, and a check for updates flagging just the apps whose source is newer, the apps loading on a sign-in with none installed yet - no .apps folder at all, or an empty one - and an app and a single-instance template app installed from the drive after it, an app installed straight from a zip in the drive, from a folder of it or its root, and the calendar itself: an event, a repeating event with a reminder, a search over years of entries listing what is to come first and naming each year that isn't this one, a task through
completion, the Agenda opening at today and another week at its start and a searched entry in view there and in the Day view, with today's name clear of its date and a task's tick in its title's colour, one occurrence taken out of a series and the rest of it ended, an .ics imported twice
and exported again, a calendar left behind by the previous app opening unchanged and
still workable by it afterwards, what this app writes read back by the server's own iCalendar
parser rather than its own, an event dragged over a month boundary with its file following
while a repeating occurrence dropped on another day snaps back and a same-day move asks this,
this-and-following or all with each answer read off the files, a calendar shared read-only
with a second account that sees it and cannot write into it, an entry shared between two
accounts staying live at both ends, a whole calendar shared from the directory every account
starts with being taken in and written to, everything one account holds carried into another
with nothing lost on the way, a create, edit and delete of one entry fired together leaving
nothing behind and a deleted calendar taking only its own directory, and the boundary the
calendar's sandbox is held to - including messages naming a place outside it - and an upload,
a download and a folder zip each cancelled part way, from the toast and (firefox) from the
browser's downloads list, with nothing left behind and nothing more fetched. Every
assertion is on the bytes -
hashed against the source, unzipped and compared, a rendered canvas with real dimensions, or the
stored .ics read back out of the store - never on a file or an app merely appearing.

The calendar tests drive the app the way a person does, through the dialogs inside its sandboxed
frame, and then read what was written with the same App handle the host itself uses (`CalendarApp`
holds both halves). The app keeps its own state to itself, so nothing in these tests reaches into
it: what the page shows comes from the document, what was stored comes from the store.

Scratch directories - browser profiles, download directories, the server's own data - go
through `Temp.directory`, which removes them when the JVM exits. A run leaves hundreds of
megabytes of them otherwise, and where the system temp directory is a tmpfs that is enough,
after a few runs, to fail the next one; the symptom is a page that never loads rather than
anything naming the disk. The fixture cache under `peergos-browser-fixtures` is deliberately
kept between runs.

The html viewer test signs up its own user. `/peergos/` is a magic prefix to the sandbox service
worker, marking an absolute drive path of the form `/peergos/<username>/<rest>` which it redirects
to `/<username>/<rest>`. The admin account is itself called `peergos`, so viewing html from it
gets redirected as though the first directory name were the username, and renders nothing.

The download tests are skipped on webkitgtk and safari: neither driver has a download directory
capability, so there is nowhere to look for the file. safaridriver additionally has no remote file
upload, so the upload tests hand the app the file list the picker would have produced, the same
fallback the folder upload uses everywhere except chromium. Only chromedriver can drive the folder
picker; marionette refuses a directory outright and WebKitWebDriver takes it as a single file, so
elsewhere the folder upload hands the app the same flat webkitRelativePath list the browser would
have built.

Everything below is still to do, on each of firefox, chromium and webkitgtk.

#### account stuff
* sign up
* sign up password warning for "123456"
* sign up password warning for < 12 chars
* sign in
* sign out
#### single user stuff
* upload file and read back (< 5mb, > 5mb)
* create dir
* rename file
* delete file
* rename dir
* delete dir
* move (drag and drop) file into subdir
* cut file, paste into subdir
* cut and paste dir into another dir
* upload file into dir and read back
* upload image and check for thumbnail
* upload movie and check for thumbnail
* public link to file
* public link to dir
* public link to image and ?open=true

#### single user media
* stream download file > 10mb (?streaming=true on url)
* play movie
* play audio
* open image inline
* open text file inline
* open binary file inline > 1mb

#### multi user
* add friend
* add friend and share file and read back from friend
* add friend, share dir, and read dir listing from friend
* check context."shared with" on a file shared with a friend
* unshare file and check friend can't see it anymore
* unfriend and check they can't see a file you shared with them
* unfollow and check you can't see a file they've shared with you
* a friend sees a newly shared file without logging out and in



