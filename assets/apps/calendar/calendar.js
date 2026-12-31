// The form shows the all-day end date inclusively; FullCalendar stores
// it exclusively.
function toFormEnd(end, allDay) {
    return allDay ? addDays(end, -1) : end;
}

function fromFormEnd(allDay) {
    if (!allDay) return new Date(endDateInput.value + 'T' + endTimeInput.value);
    return toDateInputValue(addDays(new Date(endDateInput.value + 'T00:00'), 1));
}

// --- The end of an event is a span from its start -----------------------
// Every mainstream calendar treats it that way: moving the start moves the
// end with it, and only editing the end itself changes how long the event
// is. Without that, duplicating a 10:00-11:00 event and moving it to next
// week leaves the end where it was, writing a DTEND earlier than its
// DTSTART - which RFC 5545 forbids and other clients read as broken.
//
// The span is held as whole days plus minutes-of-day and applied with local
// calendar arithmetic rather than by adding milliseconds: a 09:00-10:00
// event dragged across a daylight-saving change stays 09:00-10:00 instead
// of silently becoming an hour longer or shorter.
let formSpan = { days: 0, minutes: 60 };

function dateFromInputValue(value) {
    return new Date(value + 'T00:00');
}

function minutesOfDay(value) {
    let parts = String(value).split(':');
    return (parseInt(parts[0], 10) || 0) * 60 + (parseInt(parts[1], 10) || 0);
}

function minutesToTimeValue(total) {
    return pad(Math.floor(total / 60)) + ':' + pad(total % 60);
}

// Local midnight to local midnight, rounded: the two are 23 or 25 hours
// apart across a daylight-saving change, and that is still one day.
function daysBetweenInputDates(from, to) {
    return Math.round((dateFromInputValue(to) - dateFromInputValue(from)) / 86400000);
}

// Called when the form is filled and whenever the user edits the end: those
// are the moments the length is being chosen rather than moved.
function readFormSpan() {
    formSpan = {
        days: daysBetweenInputDates(startDateInput.value, endDateInput.value),
        minutes: allDayInput.checked ? 0 : minutesOfDay(endTimeInput.value) - minutesOfDay(startTimeInput.value)
    };
    refreshRangeValidity();
}

function applyFormSpan() {
    let allDay = allDayInput.checked;
    let days = formSpan.days;
    let minutes = allDay ? 0 : minutesOfDay(startTimeInput.value) + formSpan.minutes;
    // A span that runs past midnight - or back over it - carries into the
    // date rather than wrapping the clock.
    while (minutes < 0) { minutes += 1440; days -= 1; }
    while (minutes >= 1440) { minutes -= 1440; days += 1; }
    endDateInput.value = toDateInputValue(addDays(dateFromInputValue(startDateInput.value), days));
    showDateText(endDateInput);
    if (!allDay) endTimeInput.value = minutesToTimeValue(minutes);
    refreshRangeValidity();
}

// The guard the span alone cannot give: the user is free to set an end
// before the start by hand. Reported through the browser's own validation
// so the form simply will not submit, and always on the end *date* - the
// time input is hidden for an all-day event, and a message on a hidden
// field blocks the form with nothing on screen to explain why.
function refreshRangeValidity() {
    let allDay = allDayInput.checked;
    let start = allDay ? dateFromInputValue(startDateInput.value)
        : new Date(startDateInput.value + 'T' + startTimeInput.value);
    let end = allDay ? dateFromInputValue(endDateInput.value)
        : new Date(endDateInput.value + 'T' + endTimeInput.value);
    if (isNaN(start) || isNaN(end)) {
        endDateInput.setCustomValidity('');
        return true;
    }
    // An all-day end is stored exclusively, so the same day is a valid
    // one-day event; a timed one must actually end after it starts.
    let valid = allDay ? end >= start : end > start;
    endDateInput.setCustomValidity(valid ? ''
        : (allDay ? 'The end date cannot be before the start date'
                  : 'The event has to end after it starts'));
    return valid;
}

function computeDurationMs(start, end, allDay) {
    let from = allDay ? new Date(start + 'T00:00') : start;
    let to = allDay ? new Date(end + 'T00:00') : end;
    return wallClockMs(from, to, allDay);
}

let WEEKDAY_CODES = ['SU', 'MO', 'TU', 'WE', 'TH', 'FR', 'SA'];

function weekdayCodeOf(date) {
    return WEEKDAY_CODES[date.getDay()];
}

// 1-5 for "the nth <weekday> of this month", or -1 if this date is in
// the final 7 days of the month ("the last <weekday>").
function nthWeekdayOfMonth(date) {
    let day = date.getDate();
    let daysInMonth = new Date(date.getFullYear(), date.getMonth() + 1, 0).getDate();
    return (day + 7 > daysInMonth) ? -1 : Math.ceil(day / 7);
}

// The rule's last occurrence before `date`, within its own count or until
// and ignoring exdates - the truncation boundary for "this and following"
// splits. A cut after the rule has ended, at a date it adds, ends it where
// it ended, not later. Null if the rule has no occurrence before `date`.
function previousOccurrenceBoundary(recur, allDay, date) {
    let rr = new rrule.RRule(ruleOptions(recur, allDay));
    let result = rr.before(toFakeUtc(date), false);
    return result ? fromFakeUtc(result) : null;
}

// How many occurrences fall before targetDate - used to shrink a
// remaining COUNT when splitting a series.
function countOccurrencesBefore(recur, allDay, targetDate) {
    let rr = new rrule.RRule(rruleOptionsFor(recur, allDay));
    let fakeTarget = toFakeUtc(targetDate).getTime();
    return rr.all(function (dt) { return dt.getTime() < fakeTarget; }).length;
}

let isDarkMode = new URL(window.location.href).searchParams.get('theme') === 'dark-mode';
if (isDarkMode) document.documentElement.setAttribute('data-color-scheme', 'dark');

// Same signal as the .calendar-menu-button fix in calendar.css - turns
// off the double-click-to-edit shortcut on touch devices.
let isTouchDevice = window.matchMedia('(hover: none)').matches;
// Drag to move is for a mouse: the previous calendar had it on the desktop and
// not the phone, where a drag fights the grid's own scrolling.
let canDragEvents = window.matchMedia('(hover: hover) and (pointer: fine)').matches;

// The app's words are English, so its dates and times are written in English
// too: the browser's own English where it is set to one, so a US browser keeps
// "Dec 7, 10:00 AM" and a British one reads "7 Dec, 10:00", and web-ui's
// English, which is British, for any other language.
let APP_LOCALE = /^en(-|$)/i.test(navigator.language) ? navigator.language : 'en-GB';

// The colour anything falls back to when none was stored or supplied.
let DEFAULT_CALENDAR_COLOR = '#3788d8';

// A calendar's colour is shown exactly as it was chosen - the same value in
// the picker, the sidebar dot and every entry, in either theme. What does
// change with it is the ink on top: white on a dark colour, near-black on a
// light one, so a chip stays readable whatever colour someone picks.
function hexToRgb(hex) {
    let value = String(hex || '').trim().replace('#', '');
    if (value.length === 3) {
        value = value[0] + value[0] + value[1] + value[1] + value[2] + value[2];
    }
    if (!/^[0-9a-f]{6}$/i.test(value)) return null;
    return { r: parseInt(value.slice(0, 2), 16),
             g: parseInt(value.slice(2, 4), 16),
             b: parseInt(value.slice(4, 6), 16) };
}

// FullCalendar publishes a fixed white as its own contrast colour, so each
// chip carries the ink that actually reads on the colour it is painted in.
// Applied on mount and again whenever a calendar is recoloured: changing an
// event's colour re-renders the chip in place without re-running eventDidMount.
function paintEventInk(el, color) {
    el.style.setProperty('--pg-event-ink', contrastInkFor(color));
}

// Relative luminance, sRGB coefficients (WCAG 2.1).
function relativeLuminance(rgb) {
    let channel = function (c) {
        let v = c / 255;
        return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    };
    return 0.2126 * channel(rgb.r) + 0.7152 * channel(rgb.g) + 0.0722 * channel(rgb.b);
}

let DARK_INK = '#1d2b36';

// Whichever of the two inks actually reads better on the colour, by contrast
// ratio rather than by a guessed lightness cut-off: the two cross at 0.179,
// so a mid colour like the app's own green took white ink at 2.5:1 where the
// dark one gives 5.9:1.
function contrastInkFor(hex) {
    let rgb = hexToRgb(hex);
    if (!rgb) return '#ffffff';
    let luminance = relativeLuminance(rgb);
    let onWhite = 1.05 / (luminance + 0.05);
    let onDark = (luminance + 0.05) / (relativeLuminance(hexToRgb(DARK_INK)) + 0.05);
    return onDark > onWhite ? DARK_INK : '#ffffff';
}

// Calendars and events both come from the Peergos host (Calendar.vue)
// over postMessage - see "Peergos host bridge" near the end of this file.
// `primary: true` can't be deleted (it's the account's own first
// calendar). `readOnly: true` marks one shared *with* you, or the whole
// app opened as a guest - see isCalendarWritable().
let calendars = [];

// Host bridge state. Declared here rather than beside the bridge functions
// at the end of the file: calendar.render() fires datesSet, which reaches
// requestMonthIfMissing before a `let` further down would be initialised.
let hostWindow = null;
let hostOrigin = null;
let hostUsername = null;
let isGuestSession = false;
// A secret link can carry write access. It is a capability on one file and nothing
// else - there are no calendars behind it - so this is the only say in whether
// anything in a guest session can be written.
let linkWritable = false;

// Whether the account has the Peergos Email app, told to us in `ping`. With
// it, emailing an event attaches the real .ics; without it the best we can
// do is a mailto: carrying a plain-text summary.
let hostHasEmailApp = false;

// Where each event's file currently lives, keyed by event id. An edit that
// changes the date, the calendar, or recurring-ness moves the file, and the
// old path has to be deleted explicitly - the host's own save path only
// ever writes the new one.
let eventPlacements = Object.create(null);

// year*12+(month-1) values already loaded, so scrolling back to a month
// and forward again doesn't add every event in it a second time.
let loadedYearMonths = Object.create(null);

// Overrides read out of a series' own file (the previous calendar's
// layout), keyed by series id. Saving or deleting anything in that series
// rewrites or removes the file, taking the other entries in it along, so
// they are given files of their own at that moment - see migrateOverridesOf.
let unmigratedOverrides = Object.create(null);

// Every task, dated or not, lives here - this array is the source of truth.
// Dated ones are mirrored onto the grid as all-day items (syncTaskEvent) so
// they sit beside the events competing for that day; an undated one has no
// place on a grid and exists only in the panel.
let tasks = [];
let showCompletedTasks = false;
let editingTaskId = null;

// Which calendar each task's file is currently stored under. Moving a task
// to another calendar moves its file, so the old one has to be deleted -
// the same rule events follow with eventPlacements.
let taskCalendars = Object.create(null);

let emailChoiceBackdrop = document.getElementById('email-choice-modal-backdrop');
let emailChoiceConfirmButton = document.getElementById('email-choice-confirm');
let emailChoiceCancelButton = document.getElementById('email-choice-cancel');

let taskModalBackdrop = document.getElementById('task-modal-backdrop');
let taskForm = document.getElementById('task-form');
let taskModalHeading = document.getElementById('task-modal-heading');
let taskTitleInput = document.getElementById('task-title');
let taskCalendarSelect = document.getElementById('task-calendar');
let taskHasDueInput = document.getElementById('task-has-due');
let taskDueFields = document.getElementById('task-due-fields');
let taskDueDateInput = document.getElementById('task-due-date');
let taskDueTimeInput = document.getElementById('task-due-time');
let taskDueAllDayInput = document.getElementById('task-due-all-day');
let taskReminderSelect = document.getElementById('task-reminder');
let taskWhenFields = document.getElementById('task-when-fields');
let taskRepeatFreqInput = document.getElementById('task-repeat-freq');
let taskRepeatDetails = document.getElementById('task-repeat-details');
let taskRepeatIntervalInput = document.getElementById('task-repeat-interval');
let taskRepeatIntervalUnit = document.getElementById('task-repeat-interval-unit');
let taskDescriptionInput = document.getElementById('task-description');
let taskDeleteButton = document.getElementById('task-delete');
let taskCancelButton = document.getElementById('task-cancel');
let taskSaveButton = document.getElementById('task-save');
let taskList = document.getElementById('task-list');
let taskCountBadge = document.getElementById('task-count');
let showCompletedButton = document.getElementById('show-completed-tasks');

let modalBackdrop = document.getElementById('event-modal-backdrop');
let form = document.getElementById('event-form');
let titleInput = document.getElementById('event-title');
let calendarSelectInput = document.getElementById('event-calendar');
let allDayInput = document.getElementById('event-all-day');
let startDateInput = document.getElementById('event-start-date');
let startTimeInput = document.getElementById('event-start-time');
let endDateInput = document.getElementById('event-end-date');
let endTimeInput = document.getElementById('event-end-time');
let locationInput = document.getElementById('event-location');
let repeatSection = document.getElementById('event-repeat-section');
let repeatFreqInput = document.getElementById('event-repeat-freq');
let repeatDetails = document.getElementById('event-repeat-details');
let repeatIntervalInput = document.getElementById('event-repeat-interval');
let repeatIntervalUnit = document.getElementById('event-repeat-interval-unit');
let repeatEndInput = document.getElementById('event-repeat-end');
let repeatUntilInput = document.getElementById('event-repeat-until');
let repeatCountRow = document.getElementById('event-repeat-count-row');
let repeatCountInput = document.getElementById('event-repeat-count');
let repeatWeekdayRow = document.getElementById('event-repeat-weekday-row');
let repeatMonthdayRow = document.getElementById('event-repeat-monthday-row');
let repeatMonthdayInput = document.getElementById('event-repeat-monthday');
let repeatNthRow = document.getElementById('event-repeat-nth-row');
let repeatOrdinalInput = document.getElementById('event-repeat-ordinal');
let repeatNthWeekdayInput = document.getElementById('event-repeat-nth-weekday');
let repeatMonthRow = document.getElementById('event-repeat-month-row');
let repeatMonthInput = document.getElementById('event-repeat-month');
let weekdayToggleButtons = Array.prototype.slice.call(document.querySelectorAll('.weekday-toggle'));
let repeatMonthlyModeInput = document.getElementById('event-repeat-monthly-mode');
let statusInput = document.getElementById('event-status');
let descriptionInput = document.getElementById('event-description');
let eventReminderSelect = document.getElementById('event-reminder');
let deleteButton = document.getElementById('event-delete');
let saveButton = document.getElementById('event-save');
let cancelButton = document.getElementById('event-cancel');
let modalHeading = document.getElementById('event-modal-heading');
// Set while a dialog for a calendar we cannot write is open, so the repeat
// section's own enabling does not undo it.
let isReadOnlyForm = false;
let editableFields = [
    titleInput, calendarSelectInput, allDayInput, startDateInput, startTimeInput, endDateInput, endTimeInput,
    locationInput, repeatFreqInput, repeatIntervalInput, repeatEndInput, repeatUntilInput,
    repeatCountInput, statusInput, descriptionInput, repeatMonthlyModeInput,
    repeatMonthdayInput, repeatOrdinalInput, repeatNthWeekdayInput, repeatMonthInput
].concat(weekdayToggleButtons);

let scopeModalBackdrop = document.getElementById('scope-modal-backdrop');
let scopeSubtitle = document.getElementById('scope-subtitle');
let scopeConfirmButton = document.getElementById('scope-confirm');
let scopeCancelButton = document.getElementById('scope-cancel');


let popover = document.getElementById('event-popover');
let popoverTitle = document.getElementById('popover-title');
let popoverTime = document.getElementById('popover-time');
let popoverRepeatRow = document.getElementById('popover-repeat-row');
let popoverRepeat = document.getElementById('popover-repeat');
let popoverLocationRow = document.getElementById('popover-location-row');
let popoverLocation = document.getElementById('popover-location');
let popoverDescriptionRow = document.getElementById('popover-description-row');
let popoverDescription = document.getElementById('popover-description');
let popoverCopyLocationButton = document.getElementById('popover-copy-location');
let popoverReminderRow = document.getElementById('popover-reminder-row');
let popoverReminder = document.getElementById('popover-reminder');
let popoverCalendarRow = document.getElementById('popover-calendar-row');
let popoverCalendar = document.getElementById('popover-calendar');
let popoverCalendarSwatch = document.getElementById('popover-calendar-swatch');
let popoverActions = document.getElementById('popover-actions');
let popoverCloseButton = document.getElementById('popover-close');
let popoverEditButton = document.getElementById('popover-edit');
let popoverDuplicateButton = document.getElementById('popover-duplicate');
let popoverExportButton = document.getElementById('popover-export');
let popoverEmailButton = document.getElementById('popover-email');
let popoverShareButton = document.getElementById('popover-share');
let popoverDeleteButton = document.getElementById('popover-delete');
let icsFileInput = document.getElementById('ics-file-input');
let toolbarAddButton = document.getElementById('toolbar-add-button');
let addMenu = document.getElementById('add-menu');
let addMenuEventButton = document.getElementById('add-menu-event');
let addMenuTaskButton = document.getElementById('add-menu-task');
let gotoDateBackdrop = document.getElementById('goto-date-backdrop');
let pullHint = document.getElementById('pull-hint');
let gotoDateMonthInput = document.getElementById('goto-date-month');
let gotoDateYearInput = document.getElementById('goto-date-year');
let gotoDateYearDownButton = document.getElementById('goto-date-year-down');
let gotoDateYearUpButton = document.getElementById('goto-date-year-up');
let overflowMenuButton = document.getElementById('overflow-menu-button');
let overflowMenu = document.getElementById('overflow-menu');
let overflowImportButton = document.getElementById('overflow-import-button');
let overflowRefreshButton = document.getElementById('overflow-refresh-button');
let searchBar = document.getElementById('search-bar');
let searchButton = document.getElementById('search-button');
let searchClearButton = document.getElementById('search-clear-button');
let searchInput = document.getElementById('search-input');
let searchResults = document.getElementById('search-results');
let utilityBar = document.getElementById('utility-bar');
let searchOpenButton = document.getElementById('search-open-button');
let phoneTitle = document.getElementById('phone-title');
let viewMenuWrap = document.getElementById('view-menu-wrap');
let viewMenuButton = document.getElementById('view-menu-button');
let viewMenuLabel = document.getElementById('view-menu-label');
let viewMenu = document.getElementById('view-menu');

let sidebar = document.getElementById('sidebar');
let sidebarBackdrop = document.getElementById('sidebar-backdrop');
let sidebarToggleButton = document.getElementById('sidebar-toggle-button');
let calendarListEl = document.getElementById('calendar-list');
let addCalendarButton = document.getElementById('add-calendar-button');
let calendarModalBackdrop = document.getElementById('calendar-modal-backdrop');
let calendarForm = document.getElementById('calendar-form');
let calendarModalHeading = document.getElementById('calendar-modal-heading');
let calendarNameInput = document.getElementById('calendar-name-input');
let calendarDeleteButton = document.getElementById('calendar-delete');
let calendarEmptyButton = document.getElementById('calendar-empty');
let calendarColorValue = document.getElementById('calendar-color-value');
let colorModalBackdrop = document.getElementById('color-modal-backdrop');
let colorField = document.getElementById('color-field');
let colorFieldThumb = document.getElementById('color-field-thumb');
let colorHue = document.getElementById('color-hue');
let colorPreview = document.getElementById('color-preview');
let colorHexInput = document.getElementById('color-hex');
let colorApplyButton = document.getElementById('color-apply');
let colorCancelButton = document.getElementById('color-cancel');
let loadProgressEl = document.getElementById('load-progress');
let calendarColorCustom = document.getElementById('calendar-color-custom');
let calendarCancelButton = document.getElementById('calendar-cancel');
let confirmModalBackdrop = document.getElementById('confirm-modal-backdrop');
let confirmModalMessage = document.getElementById('confirm-modal-message');
let confirmCancelButton = document.getElementById('confirm-cancel');
let confirmOkButton = document.getElementById('confirm-ok');
let importSummaryModalBackdrop = document.getElementById('import-summary-modal-backdrop');
let importSummaryMessage = document.getElementById('import-summary-message');
let importSummaryOkButton = document.getElementById('import-summary-ok');
let importModalBackdrop = document.getElementById('import-modal-backdrop');
let importForm = document.getElementById('import-form');
let importFileLine = document.getElementById('import-file');
let importEventsInput = document.getElementById('import-events');
let importEventsLabel = document.getElementById('import-events-label');
let importEventsDates = document.getElementById('import-events-dates');
let importTasksInput = document.getElementById('import-tasks');
let importTasksLabel = document.getElementById('import-tasks-label');
let importTasksDates = document.getElementById('import-tasks-dates');
let importCalendarSelect = document.getElementById('import-calendar');
let importNewCalendar = document.getElementById('import-new-calendar');
let importNewName = document.getElementById('import-new-name');
let importNewError = document.getElementById('import-new-error');
let importDuplicatesLine = document.getElementById('import-duplicates');
let importNote = document.getElementById('import-note');
let importCancelButton = document.getElementById('import-cancel');
let importConfirmButton = document.getElementById('import-confirm');

let editingEvent = null;
let editScope = 'all';
let pendingScopeEvent = null;
let pendingScopeAction = 'edit';
let popoverEvent = null;
// What had the keyboard before details that took it, which it goes back to as they close
let popoverOpener = null;
// When the host was last asked to open a link from the details.
let linkAskedAt = 0;
// A screen too short for the bars and a grid at once (calendar.css)
let SHORT_SCREEN = window.matchMedia('(max-height: 480px)');

function setInputMode(allDay) {
    startTimeInput.style.display = allDay ? 'none' : '';
    endTimeInput.style.display = allDay ? 'none' : '';
    startTimeInput.required = !allDay;
    endTimeInput.required = !allDay;
}

let intervalUnitLabels = { daily: 'day(s)', weekly: 'week(s)', monthly: 'month(s)', yearly: 'year(s)' };

function selectedWeekdays() {
    return weekdayToggleButtons.filter(function (b) { return b.classList.contains('selected'); }).map(function (b) { return b.dataset.day; });
}

function setSelectedWeekdays(codes) {
    weekdayToggleButtons.forEach(function (b) { b.classList.toggle('selected', codes.indexOf(b.dataset.day) !== -1); });
}

function formStartDate() {
    return new Date(startDateInput.value + 'T00:00');
}

function updateRepeatVisibility() {
    let freq = repeatFreqInput.value;
    let repeating = !!freq;
    repeatDetails.style.display = repeating ? '' : 'none';
    repeatIntervalUnit.textContent = intervalUnitLabels[freq] || 'day(s)';
    let endMode = repeatEndInput.value;
    // the field's wrapper, so its written-out date goes with it
    repeatUntilInput.parentElement.style.display = (repeating && endMode === 'until') ? '' : 'none';
    repeatCountRow.style.display = (repeating && endMode === 'count') ? '' : 'none';
    repeatWeekdayRow.style.display = (freq === 'weekly') ? '' : 'none';
    let byMonth = freq === 'monthly' || freq === 'yearly';
    repeatMonthlyModeInput.style.display = byMonth ? '' : 'none';
    let byWeekdayOfMonth = byMonth && repeatMonthlyModeInput.value === 'nthWeekday';
    // The day of the month is the same control for monthly and yearly; the
    // month beside it is what makes it a yearly date.
    repeatMonthdayRow.style.display = (repeating && !byWeekdayOfMonth
        && (freq === 'monthly' || freq === 'yearly')) ? '' : 'none';
    repeatNthRow.style.display = byWeekdayOfMonth ? '' : 'none';
    repeatMonthRow.style.display = (freq === 'yearly') ? '' : 'none';
    if (freq === 'weekly' && !selectedWeekdays().length) setSelectedWeekdays([weekdayCodeOf(formStartDate())]);
    // A control the form is not showing takes no part in it. Left enabled, a
    // number typed out of range in one mode blocks the save in another, with
    // nothing on screen for the browser to point the message at.
    [[repeatIntervalInput, repeating], [repeatUntilInput, repeating && endMode === 'until'],
     [repeatCountInput, repeating && endMode === 'count'],
     [repeatMonthdayInput, repeatMonthdayRow.style.display !== 'none'],
     [repeatOrdinalInput, byWeekdayOfMonth], [repeatNthWeekdayInput, byWeekdayOfMonth],
     [repeatMonthInput, freq === 'yearly'], [repeatMonthlyModeInput, byMonth]
    ].forEach(function (pair) {
        if (!pair[1]) pair[0].disabled = true;
        else if (!isReadOnlyForm) pair[0].disabled = false;
    });
}

// What the repeat controls read back the moment they are filled in, before
// anyone has touched them. A rule the dialog cannot show whole - several months,
// a week number - does not come back out of these controls as the same thing
// that went in, and measuring "did the user change the repeat?" against the rule
// itself would call that difference a change nobody made, and rewrite a rule
// that should have been left exactly as another client wrote it.
let recurFormBaseline = null;
// Where the series ends as the dialog showed it, to tell whether the user changed it.
let recurFormEndShown = null;

function populateRecurForm(recur) {
    repeatFreqInput.value = recur ? recur.freq : '';
    repeatIntervalInput.value = recur ? recur.interval : 1;
    repeatEndInput.value = recur ? recur.end : 'never';
    repeatUntilInput.value = (recur && recur.until) ? recur.until : '';
    repeatCountInput.value = (recur && recur.count) ? recur.count : 10;
    let byday = (recur && recur.byday) || [];
    setSelectedWeekdays(recur && recur.freq === 'weekly' ? byday : []);
    let ordinal = (recur && (recur.freq === 'monthly' || recur.freq === 'yearly') && byday.length)
        ? String(byday[0]).match(/^(-?\d+)(SU|MO|TU|WE|TH|FR|SA)$/) : null;
    repeatMonthlyModeInput.value = ordinal ? 'nthWeekday' : 'dayOfMonth';
    // Whatever the rule does not say is filled in from the start date, which
    // is where an event with no BY part of its own repeats anyway.
    let start = formStartDate();
    repeatOrdinalInput.value = ordinal ? ordinal[1] : String(nthWeekdayOfMonth(start));
    repeatNthWeekdayInput.value = ordinal ? ordinal[2] : weekdayCodeOf(start);
    repeatMonthdayInput.value = (recur && recur.bymonthday) || start.getDate();
    repeatMonthInput.value = (recur && recur.bymonth) || (start.getMonth() + 1);
    updateRepeatVisibility();
    recurFormBaseline = (recur && recur.source) ? recurFormFields(readRecurFromForm()) : null;
    let shown = readRecurFromForm();
    recurFormEndShown = shown ? { end: shown.end, until: shown.until, count: shown.count } : null;
}

function readRecurFromForm() {
    let freq = repeatFreqInput.value;
    if (!freq) return null;
    let end = repeatEndInput.value;
    let recur = {
        freq: freq,
        interval: parseInt(repeatIntervalInput.value, 10) || 1,
        end: end,
        until: end === 'until' ? repeatUntilInput.value : null,
        count: end === 'count' ? (parseInt(repeatCountInput.value, 10) || 1) : null,
        exdates: []
    };
    let start = formStartDate();
    if (freq === 'weekly') {
        let days = selectedWeekdays();
        recur.byday = days.length ? days : [weekdayCodeOf(start)];
    } else if ((freq === 'monthly' || freq === 'yearly') && repeatMonthlyModeInput.value === 'nthWeekday') {
        recur.byday = [repeatOrdinalInput.value + repeatNthWeekdayInput.value];
        // A yearly rule needs its month named: without one, "the third Monday"
        // is the third Monday of the year rather than of a month.
        if (freq === 'yearly') {
            let month = parseInt(repeatMonthInput.value, 10);
            recur.bymonth = (month >= 1 && month <= 12) ? month : start.getMonth() + 1;
        }
    } else if (freq === 'monthly' || freq === 'yearly') {
        // A rule with no BY part of its own repeats on the start date's own day,
        // so only a day that differs from it is worth writing down - that keeps
        // every rule this app has already written byte for byte the same.
        // Anything the number field cannot give us falls back to the start
        // date, which is where a rule with no BY part repeats anyway - never
        // to NaN, which would reach the file as a rule nothing can read.
        let day = parseInt(repeatMonthdayInput.value, 10);
        let month = parseInt(repeatMonthInput.value, 10);
        if (!(day >= 1 && day <= 31)) day = start.getDate();
        if (!(month >= 1 && month <= 12)) month = start.getMonth() + 1;
        let ownDay = day === start.getDate();
        let ownMonth = month === start.getMonth() + 1;
        if (freq === 'yearly' && !(ownDay && ownMonth)) {
            // Both halves or neither: a rule that names only the month would
            // still take its day from the start date, and move with it.
            recur.bymonthday = day;
            recur.bymonth = month;
        } else if (freq === 'monthly' && !ownDay) {
            recur.bymonthday = day;
        }
    }
    return recur;
}

// --- Repeating tasks ---------------------------------------------------
// A task repeats through the same RRULE an event does - VTODO takes one, and
// every client that reads tasks over CalDAV honours it. The control is the
// short form task apps offer (how often, and how many of those): the weekday
// picker, the nth-weekday mode and the end conditions belong to an event's
// series, where occurrences are laid out on a grid. A rule from another
// client that says more than this is kept exactly as it came unless the user
// changes the repeat here.
let TASK_INTERVAL_UNITS = { daily: 'day(s)', weekly: 'week(s)', monthly: 'month(s)', yearly: 'year(s)' };

function updateTaskRepeatVisibility() {
    let freq = taskRepeatFreqInput.value;
    taskRepeatDetails.style.display = freq ? '' : 'none';
    taskRepeatIntervalUnit.textContent = TASK_INTERVAL_UNITS[freq] || 'day(s)';
}

function populateTaskRepeatForm(recur) {
    taskRepeatFreqInput.value = recur ? recur.freq : '';
    taskRepeatIntervalInput.value = recur ? recur.interval : 1;
    updateTaskRepeatVisibility();
}

// `existing` is what the task carried in: an unchanged rule is handed back
// untouched, so a COUNT, an UNTIL or a BYDAY this form cannot show survives
// an edit of the task's name.
function readTaskRepeatForm(existing) {
    let freq = taskRepeatFreqInput.value;
    if (!freq) return null;
    let interval = parseInt(taskRepeatIntervalInput.value, 10) || 1;
    if (existing && existing.freq === freq && existing.interval === interval) return existing;
    return { freq: freq, interval: interval, end: 'never', until: null, count: null, exdates: [], dtstart: null };
}

// Completing a repeating task moves it to its next occurrence rather than
// closing it - what every task app does with a repeat, and what a client
// reading the same VTODO expects to find. A series that has run out has no
// next occurrence, so that one completes for good.
function taskDueAsIcsLocal(task) {
    return toLocalInputValue(task.due, task.dueAllDay);
}

// The rule counts from where the series started, which is not where the task
// is now: advancing re-anchors nothing, or a rule limited to N occurrences
// would hand out N more every time one was ticked off.
function nextTaskOccurrence(task) {
    if (!task.recur || !task.due) return null;
    let recur = task.recur.dtstart ? task.recur
        : Object.assign({}, task.recur, { dtstart: taskDueAsIcsLocal(task) });
    let after = buildRRuleSet(recur, task.dueAllDay).after(toFakeUtc(task.due), false);
    return after ? fromFakeUtc(after) : null;
}

// Whole-series editing shows the SERIES' true original start/end, not
// whichever occurrence was clicked - otherwise saving would shift the
// whole series. Real dtstart lives in extendedProps.recur.dtstart.
function seriesFormRange(ev, recur, allDay) {
    let occurrenceDurationMs = wallClockMs(ev.start, ev.end || ev.start, allDay);
    let seriesStart = allDay ? new Date(recur.dtstart + 'T00:00') : new Date(recur.dtstart);
    let seriesEndExclusive = plusWallClock(seriesStart, occurrenceDurationMs);
    return { start: seriesStart, end: toFormEnd(seriesEndExclusive, allDay) };
}

// "This and following": remaining count reduced by occurrences already
// past, so the form doesn't show the original total.
function adjustRecurForFollowing(ev, masterRecur, allDay) {
    let recur = Object.assign({}, masterRecur);
    if (recur.end === 'count' && recur.count) {
        let consumed = countOccurrencesBefore(masterRecur, allDay, ev.start);
        recur.count = Math.max(1, masterRecur.count - consumed);
    }
    return recur;
}

function extraPropsOf(ev) {
    return { location: ev.extendedProps.location, status: ev.extendedProps.status,
        description: ev.extendedProps.description, calendarId: ev.extendedProps.calendarId,
        reminder: ev.extendedProps.reminder, sourceLines: ev.extendedProps.sourceLines };
}

function colorForCalendarId(calendarId) {
    let cal = getCalendarById(calendarId);
    return cal ? cal.color : DEFAULT_CALENDAR_COLOR;
}

// --- .ics (RFC 5545) export/import ---

function escapeIcsText(str) {
    return String(str)
        .replace(/\\/g, '\\\\')
        .replace(/;/g, '\\;')
        .replace(/,/g, '\\,')
        .replace(/\r\n|[\r\n]/g, '\\n');
}

// RFC 5545 folds at 75 octets, not characters: measured as UTF-8 and broken
// only between characters, so a multi-byte one is never cut in half.
let ICS_LINE_OCTETS = 75;
let utf8Encoder = new TextEncoder();
function foldIcsLine(line) {
    if (utf8Encoder.encode(line).length <= ICS_LINE_OCTETS) return line;
    let folded = '';
    let current = '';
    let used = 0;
    let budget = ICS_LINE_OCTETS;
    for (let ch of line) {
        let size = utf8Encoder.encode(ch).length;
        if (used + size > budget) {
            folded += (folded ? '\r\n ' : '') + current;
            current = '';
            used = 0;
            budget = ICS_LINE_OCTETS - 1;   // the continuation line's leading space
        }
        current += ch;
        used += size;
    }
    return folded + (folded ? '\r\n ' : '') + current;
}

function icsDateStamp(date) {
    return toDateInputValue(date).replace(/-/g, '');
}

// Local wall-clock stamp (no Z, no offset) - used for TZID-qualified
// values, where the offset lives in the TZID param instead.
function icsDateTimeStamp(date) {
    return icsDateStamp(date) + 'T' + toTimeInputValue(date).replace(':', '') + '00';
}

function icsUtcStamp(date) {
    return date.toISOString().replace(/[-:]/g, '').split('.')[0] + 'Z';
}

// RFC 5545 UTC-OFFSET ("-0500", "+0530"), not Intl's "GMT-05:00" form.
function formatIcsUtcOffset(minutes) {
    let sign = minutes < 0 ? '-' : '+';
    let abs = Math.abs(minutes);
    return sign + pad(Math.floor(abs / 60)) + pad(abs % 60);
}

// No tzid: a fixed UTC instant (single events - simplest, universally
// interoperable). With tzid: local wall-clock value + TZID param
// (recurring series - keeps occurrences pinned to local time across DST;
// see buildVTimeZoneBlock()).
function icsDtLine(name, date, allDay, tzid) {
    if (allDay) return name + ';VALUE=DATE:' + icsDateStamp(date);
    if (tzid) return name + ';TZID=' + tzid + ':' + icsDateTimeStamp(date);
    return name + ':' + icsUtcStamp(date);
}

// Y/M/D/H/M/S wall-clock reading of a UTC instant in an arbitrary IANA
// zone (not the browser's own) - used to compute VTIMEZONE observance
// DTSTARTs, which must be expressed in that zone's own local time.
function wallClockPartsInZone(zone, utcMs) {
    let parts = new Intl.DateTimeFormat('en-US', {
        timeZone: zone, hourCycle: 'h23',
        year: 'numeric', month: '2-digit', day: '2-digit',
        hour: '2-digit', minute: '2-digit', second: '2-digit'
    }).formatToParts(new Date(utcMs));
    let get = function (type) { return parts.find(function (p) { return p.type === type; }).value; };
    return { y: +get('year'), mo: +get('month') - 1, d: +get('day'), hh: +get('hour'), mi: +get('minute'), ss: +get('second') };
}

// Generates a VTIMEZONE for `zone` covering roughly the last year
// through the next 5 - a coarse monthly scan finds which months have a
// transition, then each is bisected down to the minute. Pure
// compatibility aid for parsers that don't resolve a bare IANA TZID by
// name (most do); this app's own DTSTART/EXDATE/UNTIL values are already
// correct via the TZID string alone.
function buildVTimeZoneBlock(zone) {
    let startYear = new Date().getFullYear() - 1;
    let endYear = startYear + 6;
    let rangeStartMs = Date.UTC(startYear, 0, 1);
    let rangeEndMs = Date.UTC(endYear, 0, 1);

    let samples = [];
    for (let ms = rangeStartMs; ms < rangeEndMs; ms += 30 * 24 * 3600000) {
        samples.push({ ms: ms, offset: tzOffsetMinutesAt(zone, ms) });
    }
    samples.push({ ms: rangeEndMs, offset: tzOffsetMinutesAt(zone, rangeEndMs) });

    let transitions = [];
    for (let i = 1; i < samples.length; i++) {
        if (samples[i].offset === samples[i - 1].offset) continue;
        let lo = samples[i - 1].ms, hi = samples[i].ms;
        let loOffset = samples[i - 1].offset;
        while (hi - lo > 60000) {
            let mid = lo + Math.floor((hi - lo) / 2 / 60000) * 60000;
            if (tzOffsetMinutesAt(zone, mid) === loOffset) lo = mid; else hi = mid;
        }
        transitions.push({ atUtcMs: hi, fromOffset: loOffset, toOffset: tzOffsetMinutesAt(zone, hi) });
    }

    let lines = ['BEGIN:VTIMEZONE', 'TZID:' + zone];
    if (!transitions.length) {
        // No DST in this window - one flat observance covers it all.
        let offset = tzOffsetMinutesAt(zone, rangeStartMs);
        lines.push(
            'BEGIN:STANDARD',
            'DTSTART:' + icsDateTimeStamp(new Date(startYear, 0, 1)),
            'TZOFFSETFROM:' + formatIcsUtcOffset(offset),
            'TZOFFSETTO:' + formatIcsUtcOffset(offset),
            'END:STANDARD'
        );
    } else {
        transitions.forEach(function (t) {
            let wc = wallClockPartsInZone(zone, t.atUtcMs);
            let kind = t.toOffset > t.fromOffset ? 'DAYLIGHT' : 'STANDARD';
            lines.push(
                'BEGIN:' + kind,
                'DTSTART:' + icsDateTimeStamp(new Date(wc.y, wc.mo, wc.d, wc.hh, wc.mi, wc.ss)),
                'TZOFFSETFROM:' + formatIcsUtcOffset(t.fromOffset),
                'TZOFFSETTO:' + formatIcsUtcOffset(t.toOffset),
                'END:' + kind
            );
        });
    }
    lines.push('END:VTIMEZONE');
    return lines;
}

// "2026-08-15"/"2026-08-15T07:00" to RFC 5545's compact form.
function toIcsCompact(dashColonStr, allDay) {
    if (allDay) return dashColonStr.replace(/-/g, '');
    let parts = dashColonStr.split('T');
    return parts[0].replace(/-/g, '') + 'T' + parts[1].replace(':', '') + '00';
}

function sameRecurFields(a, b) {
    if (!a || !b) return false;
    let one = recurFormFields(a);
    return Object.keys(one).every(function (key) { return one[key] === b[key]; });
}

// As sameRecurFields, leaving out where the series ends.
function sameRecurFieldsBesidesEnd(a, b) {
    if (!a || !b) return false;
    let one = recurFormFields(a);
    return ['freq', 'interval', 'byday', 'bymonthday', 'bymonth']
        .every(function (key) { return one[key] === b[key]; });
}

// Carries the original rule onto a recurrence the form just rebuilt, when the
// form did not actually change any of it - saving an event after renaming it
// must not rewrite its repeat.
function carryRecurSource(from, to) {
    if (!from || !to || !from.source) return;
    // The baseline when the dialog filled itself in from this rule, the rule's
    // own fields when it did not - an occurrence detached or excluded without
    // the dialog ever opening still has to keep the series' text.
    if (!sameRecurFields(to, recurFormBaseline || from.sourceFields)) return;
    to.source = from.source;
    // Every part the text names goes with it, the ones the dialog shows too: the form's reading
    // of a rule it can't show whole is another rule (for "every Friday the 13th" it is the 13th,
    // and the day filter alone is every Friday), and the event is drawn, and its reminders set,
    // by what the file says rather than by that until the file is read again.
    ['byday', 'bymonthday', 'bymonth', 'bydayFilter', 'bymonthdayList', 'bymonthList', 'bysetpos', 'byweekno', 'byyearday', 'wkst'].forEach(function (key) {
        to[key] = from[key];
    });
    // What writing it out compares the rule against, with the file's own end: the
    // dialog shows the occurrences left from the one it opened on, so a series cut
    // there has fewer than its rule names, and keeping the file's end here lets the
    // write see the difference and replace it - with the time of day that end was
    // written for.
    let fields = recurFormFields(to);
    ['end', 'until', 'count', 'startTime', 'startZone'].forEach(function (key) { fields[key] = from.sourceFields[key]; });
    to.sourceFields = fields;
}

function recurToIcsRRuleLine(recur, allDay, tzid) {
    // A series of listed dates alone has no rule to write.
    if (!recur.freq) return null;
    // Exclusions are their own line, so a detached occurrence still leaves the
    // rule itself untouched.
    if (recur.source && sameRecurFields(recur, recur.sourceFields) && untilFitsStart(recur, allDay, tzid))
        return 'RRULE:' + recur.source;
    // Only its end moved - a series cut short by "this and following", a counted
    // task completed: the rule keeps every other part as the file had it, the ones
    // the form cannot show among them, or the series lands on days it never did.
    if (recur.source && sameRecurFieldsBesidesEnd(recur, recur.sourceFields)) {
        let kept = recur.source.split(';').filter(function (part) {
            return !/^(COUNT|UNTIL)=/i.test(part);
        });
        return 'RRULE:' + kept.concat(rruleEndParts(recur, allDay, tzid)).join(';');
    }
    let freqMap = { daily: 'DAILY', weekly: 'WEEKLY', monthly: 'MONTHLY', yearly: 'YEARLY' };
    let parts = ['FREQ=' + freqMap[recur.freq]];
    if (recur.interval > 1) parts.push('INTERVAL=' + recur.interval);
    if (recur.byday && recur.byday.length) parts.push('BYDAY=' + recur.byday.join(','));
    if (recur.bymonthday) parts.push('BYMONTHDAY=' + recur.bymonthday);
    if (recur.bymonth) parts.push('BYMONTH=' + recur.bymonth);
    // Read out of the file and carried back, though nothing here can set one.
    if (recur.bysetpos && recur.bysetpos.length) parts.push('BYSETPOS=' + recur.bysetpos.join(','));
    return 'RRULE:' + parts.concat(rruleEndParts(recur, allDay, tzid)).join(';');
}

// RFC 5545 has an UNTIL bound the starts, in DTSTART's type: a date for an all-day series,
// a time otherwise. So a rule kept as the file had it is written with a new end once the
// series has moved to another time of day or turned all-day or timed, or its start is
// written in another zone than the file's (this app writes it in this one, or UTC for a
// task's due time), where its later starts can fall either side of the old end; one that
// did none of these keeps the file's own.
function untilFitsStart(recur, allDay, tzid) {
    if (recur.end !== 'until') return true;
    let writtenIn = allDay ? '' : (tzid || 'UTC');
    return String(recur.dtstart).slice(10) === recur.sourceFields.startTime
        && writtenIn === recur.sourceFields.startZone;
}

function rruleEndParts(recur, allDay, tzid) {
    if (recur.end === 'count' && recur.count) return ['COUNT=' + recur.count];
    if (recur.end !== 'until' || !recur.until) return [];
    let untilStr = formatUntil(recur.until, recur.dtstart, allDay);
    if (allDay) return ['UNTIL=' + toIcsCompact(untilStr, true)];
    let u = new Date(untilStr);
    // A task's due time is written in UTC from the browser's own clock, and so is its end.
    if (!tzid) return ['UNTIL=' + icsUtcStamp(u)];
    // UNTIL can't carry a TZID param, and DTSTART has one here -
    // RFC 5545 (and universal real-world practice) says UNTIL
    // must then be UTC.
    let utcMs = localWallClockToUtcMs(tzid, u.getFullYear(), u.getMonth(), u.getDate(), u.getHours(), u.getMinutes(), u.getSeconds());
    return ['UNTIL=' + icsUtcStamp(new Date(utcMs))];
}

function recurToIcsRdateLine(recur, allDay, tzid) {
    if (!recur.rdates || !recur.rdates.length) return null;
    let values = recur.rdates.map(function (s) { return toIcsCompact(s, allDay); });
    if (allDay) return 'RDATE;VALUE=DATE:' + values.join(',');
    return 'RDATE;TZID=' + tzid + ':' + values.join(',');
}

function recurToIcsExdateLine(recur, allDay, tzid) {
    if (!recur.exdates || !recur.exdates.length) return null;
    let values = recur.exdates.map(function (s) { return toIcsCompact(s, allDay); });
    if (allDay) return 'EXDATE;VALUE=DATE:' + values.join(',');
    return 'EXDATE;TZID=' + tzid + ':' + values.join(',');
}

// A recurring event with no occurrence in the current range has
// ev.start === null, so duration can't be derived from start/end -
// read it off the event-store def instead.
function recurringDurationMs(eventId) {
    let defs = calendar.getCurrentData().eventStore.defs;
    let key = Object.keys(defs).find(function (k) { return defs[k].publicId === eventId; });
    let dur = key && defs[key].recurringDef && defs[key].recurringDef.duration;
    return dur ? durationSpecMs(dur) : 0;
}

// --- Keeping what this app does not model ---------------------------------
// An entry written elsewhere carries more than this app understands: attendees,
// an organiser, categories, X- properties, alarms it cannot show. Saving by
// rebuilding the block from the model would drop all of it, so the lines the
// file came with are kept and only the properties this app owns are replaced.
// Everything else stays exactly where it was, including a nested component's
// own properties (an alarm has a DESCRIPTION and a DURATION that are not the
// entry's). This is the same contract the Android mirror's writer keeps.
// UID and RECURRENCE-ID are owned too, and for the same reason as the rest: a
// single-occurrence override the previous app wrote is stored here as an event
// of its own, so it takes this app's id and stops claiming to replace an
// occurrence of another entry.
let OWNED_PROPERTIES = ['UID', 'RECURRENCE-ID', 'DTSTART', 'DTEND', 'DUE', 'DURATION', 'SUMMARY',
    'LOCATION', 'DESCRIPTION', 'STATUS', 'RRULE', 'RDATE', 'EXDATE', 'DTSTAMP', 'LAST-MODIFIED',
    'PERCENT-COMPLETE', 'COMPLETED', 'PRIORITY'];

function icsPropertyName(line) {
    let end = line.length;
    for (let i = 0; i < line.length; i++) {
        let c = line.charAt(i);
        if (c === ':' || c === ';') {
            end = i;
            break;
        }
    }
    return line.slice(0, end).trim().toUpperCase();
}

function hasIcsProperty(lines, name) {
    return !!lines && lines.some(function (line) { return icsPropertyName(line) === name; });
}

function icsPropertyValue(lines, name) {
    let found = (lines || []).find(function (line) { return icsPropertyName(line) === name; });
    if (found == null) return null;
    let colon = found.indexOf(':');
    return colon === -1 ? '' : found.substring(colon + 1).trim();
}

// True for an alarm this app would itself have written: one it can show, and so
// one it is entitled to replace. Anything else is left where it is. `fromEnd`: in a
// task with a start this app's own alarm counts from the end.
function isOwnAlarmBlock(lines, fromEnd) {
    let display = false;
    let ours = false;
    lines.forEach(function (line) {
        let name = icsPropertyName(line);
        if (name === 'ACTION') display = /:\s*DISPLAY\s*$/i.test(line);
        if (name !== 'TRIGGER') return;
        let parsed = parseIcsPropertyLine(line);
        if (!parsed) return;
        let minutes = parseIcsTriggerMinutes(parsed.value);
        ours = minutes !== null
            && (!parsed.params.VALUE || parsed.params.VALUE === 'DURATION')
            && (parsed.params.RELATED !== 'END' || (fromEnd && minutes >= 0));
    });
    return display && ours;
}

// Replaces this app's own properties inside a stored VEVENT/VTODO block, adds
// the ones that were missing, and drops nothing else. `kept` names the ones that
// stay as they came all the same.
function patchIcsBlock(sourceLines, ownLines, kept) {
    let replacements = Object.create(null);
    let alarm = [];
    let order = [];
    let inOwnAlarm = false;
    ownLines.forEach(function (line) {
        let name = icsPropertyName(line);
        if (name === 'BEGIN' && /VALARM\s*$/i.test(line)) {
            inOwnAlarm = true;
            alarm.push(line);
            return;
        }
        if (inOwnAlarm) {
            alarm.push(line);
            if (name === 'END') inOwnAlarm = false;
            return;
        }
        // The block's own BEGIN/END belong to the file being patched, not to this.
        if (name === 'BEGIN' || name === 'END') return;
        if (!replacements[name]) order.push(name);
        // Repeated properties (EXDATE can be one per date) collect in order.
        replacements[name] = (replacements[name] || []).concat([line]);
    });

    let out = [];
    let pending = null;
    let nested = 0;
    // The dialog shows one reminder, the first alarm it can show, and that is the
    // one its alarm replaces. Any other alarm of the same shape is left as it was, and
    // so is the first when alarms are kept.
    let replacedOwnAlarm = !!kept && kept.indexOf('VALARM') !== -1;
    let fromEnd = !!kept && order.indexOf('DTSTART') !== -1;
    sourceLines.forEach(function (line, index) {
        let name = icsPropertyName(line);
        // The block's own first and last lines: everything between them is what is patched.
        if (index === 0 || index === sourceLines.length - 1) {
            out.push(line);
            return;
        }
        if (pending !== null) {
            pending.push(line);
            if (name === 'BEGIN') nested++;
            if (name === 'END' && --nested === 0) {
                if (!isOwnAlarmBlock(pending, fromEnd) || replacedOwnAlarm) out = out.concat(pending);
                else replacedOwnAlarm = true;
                pending = null;
            }
            return;
        }
        if (nested === 0 && name === 'BEGIN' && /VALARM\s*$/i.test(line)) {
            pending = [line];
            nested = 1;
            return;
        }
        if (name === 'BEGIN') {
            nested++;
            out.push(line);
            return;
        }
        if (nested > 0) {
            if (name === 'END') nested--;
            out.push(line);
            return;
        }
        if (OWNED_PROPERTIES.indexOf(name) === -1 || (kept && kept.indexOf(name) !== -1)) {
            out.push(line);
            return;
        }
        if (replacements[name]) {
            out = out.concat(replacements[name]);
            delete replacements[name];
        }
        // An owned property the entry no longer has is dropped with its line.
    });
    let closing = out.pop();
    order.forEach(function (name) {
        if (replacements[name]) out = out.concat(replacements[name]);
    });
    out = out.concat(alarm);
    out.push(closing);
    return out;
}

function eventToIcsLines(ev) {
    let uid = ev.id;
    let lines = ['BEGIN:VEVENT', 'UID:' + uid, 'DTSTAMP:' + icsUtcStamp(new Date())];
    let recur = ev.extendedProps.recur;

    if (recur) {
        // TZID, not UTC - see icsDtLine().
        let tzid = ev.allDay ? null : LOCAL_TZ;
        let dtstart = ev.allDay ? new Date(recur.dtstart + 'T00:00') : new Date(recur.dtstart);
        let durationMs = ev.start ? wallClockMs(ev.start, ev.end || ev.start, ev.allDay)
            : (ev.duration ? durationSpecMs(ev.duration) : recurringDurationMs(ev.id));
        lines.push(icsDtLine('DTSTART', dtstart, ev.allDay, tzid));
        lines.push(icsDtLine('DTEND', plusWallClock(dtstart, durationMs), ev.allDay, tzid));
        let rruleLine = recurToIcsRRuleLine(recur, ev.allDay, tzid);
        if (rruleLine) lines.push(rruleLine);
        let rdateLine = recurToIcsRdateLine(recur, ev.allDay, tzid);
        if (rdateLine) lines.push(rdateLine);
        let exdateLine = recurToIcsExdateLine(recur, ev.allDay, tzid);
        if (exdateLine) lines.push(exdateLine);
    } else {
        lines.push(icsDtLine('DTSTART', ev.start, ev.allDay));
        lines.push(icsDtLine('DTEND', ev.end || ev.start, ev.allDay));
    }

    lines.push('SUMMARY:' + escapeIcsText(ev.title));
    if (ev.extendedProps.location) lines.push('LOCATION:' + escapeIcsText(ev.extendedProps.location));
    if (ev.extendedProps.description) lines.push('DESCRIPTION:' + escapeIcsText(ev.extendedProps.description));
    lines.push('STATUS:' + (ev.extendedProps.status === 'cancelled' ? 'CANCELLED' : 'CONFIRMED'));
    lines.push('LAST-MODIFIED:' + icsUtcStamp(new Date()));
    // Who made it. The previous app writes this and treats an entry that names
    // nobody as read-only, so one created here would be stuck that way there
    // without it. An entry that already names an owner keeps the one it has.
    if (hostUsername && !hasIcsProperty(ev.extendedProps.sourceLines, 'X-OWNER'))
        lines.push('X-OWNER:' + escapeIcsText(hostUsername));
    reminderToIcsLines(ev.extendedProps.reminder, ev.title).forEach(function (line) { lines.push(line); });
    lines.push('END:VEVENT');
    let source = ev.extendedProps.sourceLines;
    return withoutSharedPointer(source ? patchIcsBlock(source, lines) : lines);
}

// This calendar's own note of whose entry a snapshot is. It is how the app finds the file
// again; it means nothing to anyone we hand the entry to, so it is dropped from anything
// that leaves here - a download, an email attachment, a write back to the owner's file.
function withoutSharedPointer(lines) {
    return lines.filter(function (line) {
        return icsPropertyName(line).indexOf('X-PEERGOS-SRC-') !== 0;
    });
}

// --- Tasks ---
// A task is an iCalendar VTODO - the same file format events already use,
// so one written here opens in Thunderbird, Nextcloud Tasks or anything
// else that reads .ics. What separates it from an event is that DUE is
// optional: a task with no date has no year/month bucket to live in, which
// is why tasks get a directory of their own (see the README).
function taskToIcsLines(task) {
    let uid = task.id;
    let lines = ['BEGIN:VTODO', 'UID:' + uid, 'DTSTAMP:' + icsUtcStamp(new Date())];
    // Nothing here shows a task's place or start, which other clients write, so both
    // are kept. Without a due date that goes for everything that counts from the start.
    let undated = !task.due && !hasIcsProperty(task.sourceLines, 'DUE');
    let kept = ['LOCATION'];
    if (undated) kept.push('DTSTART', 'DURATION', 'RRULE', 'VALARM');
    if (undated || task.recur) kept.push('RDATE', 'EXDATE');
    // The start has the type of the due date (RFC 5545 3.8.2.3).
    if (task.start && !undated) lines.push(icsDtLine('DTSTART', task.start.date, task.due ? task.dueAllDay : task.start.allDay));
    if (task.due) lines.push(icsDtLine('DUE', task.due, task.dueAllDay));
    lines.push('SUMMARY:' + escapeIcsText(task.title));
    if (task.description) lines.push('DESCRIPTION:' + escapeIcsText(task.description));
    if (task.priority && task.priority !== ICS_PRIORITY_NORMAL) lines.push('PRIORITY:' + task.priority);
    if (task.completed) {
        lines.push('STATUS:COMPLETED');
        lines.push('PERCENT-COMPLETE:100');
        lines.push('COMPLETED:' + icsUtcStamp(task.completedAt || new Date()));
    } else {
        lines.push('STATUS:NEEDS-ACTION');
        // Whatever another client last said about how far along it is. This app has only
        // done and not done, so it passes that through rather than erasing it.
        if (task.percentComplete != null && parseInt(task.percentComplete, 10) !== 100)
            lines.push('PERCENT-COMPLETE:' + task.percentComplete);
    }
    lines.push('LAST-MODIFIED:' + icsUtcStamp(new Date()));
    // Both of these count from the due date, so an undated task carries
    // neither. The rule is written the same way an event's is.
    if (task.due && task.recur) {
        lines.push(recurToIcsRRuleLine(Object.assign({}, task.recur, {
            dtstart: toLocalInputValue(task.due, task.dueAllDay)
        }), task.dueAllDay, null));
    }
    if (task.due) reminderToIcsLines(task.reminder, task.title, task.start).forEach(function (line) { lines.push(line); });
    lines.push('END:VTODO');
    return task.sourceLines ? patchIcsBlock(task.sourceLines, lines, kept) : lines;
}

function exportEventAsIcs(ev) {
    downloadIcsFile(icsFileNameFor(ev.title), eventToIcsLines(ev));
}

// mailto: can't carry an attachment - sends a plain-text summary instead
// of the .ics file.
function emailEventBody(ev) {
    // the no-break spaces and word joiner are for the details' own line breaks
    let lines = [formatPopoverTime(ev).replace(/\u2060/g, '').replace(/\s/g, ' ')];
    if (ev.extendedProps.recur) lines.push(describeRecur(ev.extendedProps.recur));
    if (ev.extendedProps.location) lines.push(ev.extendedProps.location);
    if (ev.extendedProps.description) lines.push('', ev.extendedProps.description);
    return lines.join('\n');
}

// With the Peergos Email app the stored .ics goes as a real attachment, so
// the recipient can import the event rather than retype it.
//
// Without it, mail can only carry text - so the choice is put to the user
// rather than decided for them. A link is read access to the event that
// outlives the message, so it is never minted behind a single click: the
// link option leads to the share dialog, where the link is created
// deliberately and can be revoked from the same place afterwards.
function emailEvent(ev) {
    if (hostHasEmailApp && !isGuestSession) {
        hostSend(Object.assign({ type: 'emailEvent' }, hostEventRef(ev)));
        return;
    }
    if (isGuestSession || !isOursToShare(ev)) {
        emailEventAsMailto(ev);
        return;
    }
    openEmailChoice(ev);
}

let emailChoiceEvent = null;

function openEmailChoice(ev) {
    emailChoiceEvent = ev;
    let text = document.querySelector('input[name="email-mode"][value="text"]');
    if (text) text.checked = true;
    openDialog(emailChoiceBackdrop);
}

function closeEmailChoice() {
    closeDialog(emailChoiceBackdrop);
    emailChoiceEvent = null;
}

emailChoiceConfirmButton.addEventListener('click', function () {
    let ev = emailChoiceEvent;
    if (!ev) return;
    let chosen = document.querySelector('input[name="email-mode"]:checked');
    closeEmailChoice();
    if (chosen && chosen.value === 'link') {
        requestShare(Object.assign({ target: 'event' }, hostEventRef(ev)), ev.title);
    } else {
        emailEventAsMailto(ev);
    }
});

emailChoiceCancelButton.addEventListener('click', closeEmailChoice);
emailChoiceBackdrop.addEventListener('click', function (e) {
    if (e.target === emailChoiceBackdrop) closeEmailChoice();
});

// The clipboard is what this reliably delivers: a mailto: only goes
// anywhere on a machine with a mail client registered for it, and on one
// without, opening it produces nothing at all. So the details are copied
// first and the user is told, then the mail app is offered the same text
// for the machines where that does work. The host offers it: the sandbox
// this frame runs in lets it open neither a window nor another app.
function emailEventAsMailto(ev) {
    let body = emailEventBody(ev);
    copyText(ev.title + '\n' + body).then(function (copied) {
        if (copied) showToast('Event details copied');
    });
    hostSend({ type: 'openMail', subject: ev.title, body: body });
}

// A file name from a calendar's or an entry's name, in any language: what is not a letter, a
// digit, - or _ becomes one _ - with the marks on it, such as an emoji's variation selector -
// and none is left at either end.
function icsFileNameFor(name) {
    let base = String(name || '').normalize('NFC').replace(/(?:[^\p{L}\p{M}\p{N}\-_]\p{M}*)+/gu, '_')
        .replace(/^\p{M}+/u, '').replace(/^_+|_+$/g, '');
    return (base || 'calendar') + '.ics';
}

// Shared by download/email and by the per-event files written back to
// Peergos (see persistEvent) - one VEVENT there, many here.
// The zone a property is written in, from its parameters only - a TZID that
// appears in a value is text, not a reference.
function tzidOfIcsLine(line) {
    let colon = line.indexOf(':');
    let match = /;TZID=("?)([^;"]+)\1/i.exec(colon === -1 ? line : line.slice(0, colon));
    return match ? match[2] : null;
}

// Worked out once per zone: an import writes a document for every entry.
let zoneBlocks = Object.create(null);

function buildIcsDocument(veventLines, calendarName) {
    // Every TZID named in the document gets its zone defined in the same
    // document. This app writes LOCAL_TZ, but a property it preserved rather
    // than wrote can name another zone, and dropping that zone's definition
    // would leave the file saying less than the one it came from.
    let zones = [];
    veventLines.forEach(function (line) {
        let zone = tzidOfIcsLine(line);
        if (zone && zones.indexOf(zone) === -1) zones.push(zone);
    });
    let definitions = [];
    zones.forEach(function (zone) {
        try {
            definitions = definitions.concat(zoneBlocks[zone] = zoneBlocks[zone] || buildVTimeZoneBlock(zone));
        } catch (e) {
            // A zone name no browser knows (a Windows one, say). The TZID stays
            // on its property either way; only the definition can't be written.
        }
    });
    let lines = ['BEGIN:VCALENDAR', 'VERSION:2.0', 'PRODID:-//Peergos//Calendar 0.0.1//EN', 'CALSCALE:GREGORIAN'];
    // What every other calendar writes into a file it exports and reads back out of one it
    // is given. A file without it arrives elsewhere as an unnamed pile of entries.
    if (calendarName) lines.push('X-WR-CALNAME:' + escapeIcsText(calendarName));
    lines = lines
        .concat(definitions)
        .concat(veventLines)
        .concat(['END:VCALENDAR']);
    return lines.map(foldIcsLine).join('\r\n') + '\r\n';
}

// The host writes the file, not this frame: inside the Android app a blob:
// URL never reaches the download listener, and the native bridge that takes
// the text instead only exists in the host's frame.
function downloadIcsFile(filename, veventLines, calendarName) {
    hostSend({ type: 'downloadIcs', filename: filename,
        item: buildIcsDocument(veventLines, calendarName) });
}

// Walks event-store defs, not calendar.getEvents() - a recurring series
// with no occurrence in the current view still has a def. Defs are
// per-occurrence, hence the dedupe by publicId. An id can come from an
// imported UID, so the seen-set is Object.create(null) (see
// isRecognizedIanaZone for the same reasoning).
function allStoredEvents() {
    let defs = calendar.getCurrentData().eventStore.defs;
    let seen = Object.create(null);
    let events = [];
    Object.keys(defs).forEach(function (key) {
        let publicId = defs[key].publicId;
        if (!publicId || seen[publicId]) return;
        seen[publicId] = true;
        let ev = calendar.getEventById(publicId);
        if (ev) events.push(ev);
    });
    return events;
}

// Exporting the grid alone would write out only the months that happen to
// have been fetched - a silently partial file, which is the worst thing to
// hand someone who is keeping a copy. So the whole calendar is swept first
// and the file is built from that.
function exportCalendarAsIcs(calendarId) {
    let cal = getCalendarById(calendarId);
    if (!cal) return;
    // The host's spinner covers the page, but the keyboard still reaches
    // this frame - one export at a time.
    if (exportInFlight) {
        showToast('An export is already running');
        return;
    }
    exportInFlight = cal.id;
    let stored = Object.create(null);
    let storedTasks = Object.create(null);
    let asked = requestSweep({
        reason: 'export',
        calendarName: cal.id,
        onBatch: function (batch) {
            forEachParsedEntry(batch.items, function (parsed, entry) {
                parsed.events.forEach(function (payload) {
                    stored[payload.id] = eventShapeFromPayload(payload, entry.calendarName, true);
                });
                parsed.tasks.forEach(function (task) {
                    task.calendarId = entry.calendarName;
                    storedTasks[task.id] = task;
                });
            });
        },
        onDone: function (done) {
            exportInFlight = null;
            finishCalendarExport(cal, stored, storedTasks, done);
        }
    });
    if (!asked) {
        exportInFlight = null;
        showToast('Not ready yet - try again in a moment');
    }
}

function finishCalendarExport(cal, stored, storedTasks, done) {
    if (done.error === 'busy') {
        showToast('Still finishing the last export - try again in a moment', 4000);
        return;
    }
    // Anything short of a complete read is reported rather than written: a
    // file missing a year looks exactly like a file that is fine.
    if (done.error || done.failed > 0 || done.capped) {
        showToast('Could not read all of ' + cal.name + ', so nothing was exported', 5000);
        return;
    }
    // The live copy wins: an event edited in this session may still be on
    // its way to the store, and the swept copy would be the older one.
    allStoredEvents().forEach(function (ev) {
        // The grid copy of a task is not an event - it would export as a
        // VEVENT and come back from any other client as one.
        if (ev.extendedProps.isTask) return;
        // Entries other people own are theirs, and stay in their calendars whatever this
        // user does with their own. Exporting them would also write this app's own id for
        // them as the UID, which is no UID at all.
        if (isSharedEntry(ev)) return;
        if (ev.extendedProps.calendarId === cal.id) stored[ev.id] = ev;
    });
    let lines = [];
    Object.keys(stored).forEach(function (id) { lines = lines.concat(eventToIcsLines(stored[id])); });
    // The same rule as events: what is stored, with anything this session has changed
    // since laid over it.
    tasks.forEach(function (task) {
        if (task.calendarId === cal.id) storedTasks[task.id] = task;
    });
    Object.keys(storedTasks).forEach(function (id) {
        if (storedTasks[id].calendarId === cal.id) lines = lines.concat(taskToIcsLines(storedTasks[id]));
    });
    if (!lines.length) {
        showToast('There is nothing in ' + cal.name + ' to export');
        return;
    }
    downloadIcsFile(icsFileNameFor(cal.name), lines, cal.name);
}

// --- Reminders ---------------------------------------------------------
// One reminder per entry, held as minutes before the start (or before the
// due date, for a task). That is the shape the dialogs offer and the shape a
// notification needs; the file keeps it as a VALARM, which is what every
// other calendar reads.
let REMINDER_CHOICES = [
    { minutes: null, label: 'None' },
    { minutes: 0, label: 'At the time' },
    { minutes: 5, label: '5 minutes before' },
    { minutes: 10, label: '10 minutes before' },
    { minutes: 15, label: '15 minutes before' },
    { minutes: 30, label: '30 minutes before' },
    { minutes: 60, label: '1 hour before' },
    { minutes: 120, label: '2 hours before' },
    { minutes: 1440, label: '1 day before' },
    { minutes: 2880, label: '2 days before' },
    { minutes: 10080, label: '1 week before' }
];

function fillReminderChoices(select) {
    REMINDER_CHOICES.forEach(function (choice) {
        let option = document.createElement('option');
        option.value = choice.minutes == null ? '' : String(choice.minutes);
        option.textContent = choice.label;
        select.appendChild(option);
    });
}

function readReminderSelect(select) {
    return select.value === '' ? null : parseInt(select.value, 10);
}

// A reminder the app has no choice for - another client's 3 hours, say - is
// kept rather than snapped to the nearest offered one, so editing an entry
// does not quietly reschedule its alarm.
function showReminderIn(select, minutes) {
    if (minutes != null && !REMINDER_CHOICES.some(function (c) { return c.minutes === minutes; })) {
        let option = document.createElement('option');
        option.value = String(minutes);
        option.textContent = describeReminder(minutes);
        option.dataset.foreign = '1';
        select.appendChild(option);
    }
    select.querySelectorAll('option[data-foreign]').forEach(function (option) {
        if (minutes == null || option.value !== String(minutes)) option.remove();
    });
    select.value = minutes == null ? '' : String(minutes);
}

// The occurrences of one entry inside a window: a single event is its own,
// a series is expanded through the same RRuleSet the grid and search use, so
// an excluded date stays excluded here too.
function recurOccurrencesBetween(ev, from, to) {
    let recur = ev.extendedProps.recur;
    if (!recur) return ev.start && ev.start >= from && ev.start <= to ? [ev.start] : [];
    let set = buildRRuleSet(recur, ev.allDay);
    // A reminder fires before its occurrence, so the window has to open
    // early enough to catch one that has already started counting down.
    return set.between(toFakeUtc(new Date(from.getTime() - 8 * 86400000)), toFakeUtc(to), true)
        .map(fromFakeUtc);
}

// What the platform is asked to ring, and when. Only the near future is
// sent - a phone will not hold thousands of alarms, and the list is rebuilt
// whenever the grid changes, so anything further out is picked up later.
let REMINDER_HORIZON_DAYS = 14;
let MAX_SCHEDULED_REMINDERS = 40;

function collectReminders() {
    let now = Date.now();
    let until = now + REMINDER_HORIZON_DAYS * 86400000;
    let out = [];
    let add = function (id, at, title, calendarId) {
        if (at <= now || at > until) return;
        out.push({ id: id, at: at, title: title, calendar: calendarId || '' });
    };
    allStoredEvents().forEach(function (ev) {
        let minutes = ev.extendedProps.reminder;
        // A task on the grid is a view of the task itself, which is counted
        // below; a hidden calendar is one the user has just put away, and an
        // alert from it would be exactly the noise hiding it removed.
        if (ev.extendedProps.isTask || minutes == null) return;
        if (ev.extendedProps.status === 'cancelled' || !isCalendarVisible(ev.extendedProps.calendarId)) return;
        // A series rings for each occurrence in the window, not once.
        recurOccurrencesBetween(ev, new Date(now), new Date(until)).forEach(function (occurrence) {
            add(ev.id + '@' + occurrence.getTime(), occurrence.getTime() - minutes * 60000,
                ev.title, ev.extendedProps.calendarId);
        });
    });
    tasks.forEach(function (task) {
        if (task.reminder == null || !task.due || task.completed) return;
        if (!isCalendarVisible(task.calendarId)) return;
        add(task.id, task.due.getTime() - task.reminder * 60000, task.title, task.calendarId);
    });
    return out.sort(function (a, b) { return a.at - b.at; }).slice(0, MAX_SCHEDULED_REMINDERS);
}

// Rebuilt and resent as a whole list rather than one message per change: the
// host cancels what it had and schedules this, so a deleted or moved entry
// cannot leave a stray alarm behind.
let reminderSyncPending = false;

function scheduleReminders() {
    if (reminderSyncPending || isGuestSession) return;
    reminderSyncPending = true;
    setTimeout(function () {
        reminderSyncPending = false;
        hostSend({ type: 'reminders', items: collectReminders() });
    }, 500);
}

function describeReminder(minutes) {
    if (minutes === 0) return 'At the time';
    let unit = function (n, name) { return n + ' ' + name + (n === 1 ? '' : 's') + ' before'; };
    if (minutes % 10080 === 0) return unit(minutes / 10080, 'week');
    if (minutes % 1440 === 0) return unit(minutes / 1440, 'day');
    if (minutes % 60 === 0) return unit(minutes / 60, 'hour');
    return unit(minutes, 'minute');
}

// Zero parts are left out, the way other clients write them: P1D, PT1H30M.
function icsDurationFor(minutes) {
    let days = Math.floor(minutes / 1440);
    let hours = Math.floor((minutes % 1440) / 60);
    let mins = minutes % 60;
    let time = (hours ? hours + 'H' : '') + (mins ? mins + 'M' : '');
    if (!days && !time) return 'PT0M';
    return 'P' + (days ? days + 'D' : '') + (time ? 'T' + time : '');
}

// An alarm counts from the start unless it says otherwise (RFC 5545 3.8.6.3).
function reminderToIcsLines(minutes, summary, fromEnd) {
    if (minutes == null) return [];
    return ['BEGIN:VALARM', 'ACTION:DISPLAY', 'TRIGGER' + (fromEnd ? ';RELATED=END' : '') + ':-' + icsDurationFor(minutes),
        'DESCRIPTION:' + escapeIcsText(summary || 'Reminder'), 'END:VALARM'];
}

// The series back on the grid and in the store under its own id, carrying a
// rule that has just been changed: the length it was drawn with is the length
// it keeps, since the occurrences move but the events do not get longer.
function replaceMasterSeries(master, masterRecur) {
    let durationMs = wallClockMs(master.start, master.end || master.start, master.allDay);
    let payload = buildRecurringEventPayload(master.id, master.title, master.allDay,
        extraPropsOf(master), masterRecur, durationMs);
    removeFromGrid(master);
    addAndPersist(payload);
}

// By its id: a load that lands under an open form or question draws every entry
// again, and the one it was opened on is no longer the one on the grid.
function removeFromGrid(ev) {
    let drawn = calendar.getEventById(ev.id);
    if (drawn) drawn.remove();
}

// Shared by "delete this occurrence" and "edit this occurrence" (the
// latter also adds a standalone replacement event for the edited data).
function excludeOccurrenceFromMaster(master) {
    let masterRecur = Object.assign({}, master.extendedProps.recur);
    let occurrenceStr = toLocalInputValue(master.start, master.allDay);
    masterRecur.exdates = (masterRecur.exdates || []).concat([occurrenceStr]);
    replaceMasterSeries(master, masterRecur);
}

// Shared by "delete this and following" and "edit this and following".
// Ends the series at the occurrence before the split point. With none of
// its rule's dates left before it, the dates it adds may still be, and
// those stay, as a series of listed dates; so does a rule-less series'
// own start. A start off its rule is no occurrence here (RFC 5545 leaves
// that undefined, and this app never draws one). With no date of either
// kind left the series is removed outright; a rule whose dates before the
// cut are all excluded still ends there, and draws nothing.
function truncateMasterSeries(master) {
    let masterRecur = Object.assign({}, master.extendedProps.recur);
    let cut = toLocalInputValue(master.start, master.allDay);
    // Dates the series adds from here on go with the rest of it; the earlier ones stay.
    if (masterRecur.rdates) masterRecur.rdates = masterRecur.rdates.filter(function (s) { return s < cut; });
    let untilBoundary = masterRecur.freq && previousOccurrenceBoundary(masterRecur, master.allDay, master.start);
    if (untilBoundary) {
        masterRecur.end = 'until';
        masterRecur.until = toDateInputValue(untilBoundary);
        masterRecur.count = null;
        replaceMasterSeries(master, masterRecur);
        return;
    }
    let excluded = masterRecur.exdates || [];
    let left = (masterRecur.rdates || []).concat(!masterRecur.freq && masterRecur.dtstart < cut ? [masterRecur.dtstart] : [])
        .filter(function (s, i, all) { return all.indexOf(s) === i && excluded.indexOf(s) < 0; }).sort();
    if (!left.length) {
        removeAndPersist(master);
        return;
    }
    // What a file of listed dates alone parses to: nothing of the rule it had stays. The start is listed
    // too, or with one date left the file has no RDATE and reads back as a plain event, filed where this
    // one isn't (RFC 5545 counts a date both starts and lists once).
    replaceMasterSeries(master, { freq: null, interval: 1, end: 'never', until: null, count: null,
        exdates: [], dtstart: left[0], rdates: left });
}

// --- Drag to move ---------------------------------------------------------
function dragAllowed(ev, newStart) {
    if (!ev || ev.extendedProps.isTask) return false;
    if (isGuestSession || !isEntryWritable(ev)) return false;
    if (ev.extendedProps.recur && ev.start && toDateInputValue(ev.start) !== toDateInputValue(newStart)) return false;
    return true;
}

// FullCalendar has already moved the event on the grid when this runs. A plain
// event's file simply follows. A repeating occurrence is put back and the change
// applied through the scope dialog, to a copy the series no longer draws.
let pendingMove = null;
function handleDragChange(info) {
    hideEventPopover();
    let ev = info.event;
    if (!ev.extendedProps.recur) {
        persistEvent(ev);
        return;
    }
    let durationMs = ev.end ? wallClockMs(ev.start, ev.end, ev.allDay) : recurringDurationMs(ev.id);
    pendingMove = { start: ev.start, end: ev.end, allDay: ev.allDay, durationMs: durationMs };
    info.revert();
    // The occurrence as it was, not the handle that still reads as moved: the
    // exclusion or the cut-off is computed from where it stood.
    openScopeModal(info.oldEvent, 'move');
}

function moveOccurrence(ev, scope, moved) {
    let extra = extraPropsOf(ev);
    if (scope === 'all') {
        // Every occurrence: the series' own start takes the change this one's time of
        // day took, from where it was drawn to where it was dropped - a drag keeps an
        // occurrence on its day, and a resize moves nothing - and all of them take the
        // new length.
        let recur = Object.assign({}, ev.extendedProps.recur);
        let minutes = storedMinutes(toLocalInputValue(moved.start, moved.allDay)) - storedMinutes(toLocalInputValue(ev.start, ev.allDay));
        // Dragged from an added date at a time of its own, the series' time of day can go past midnight. The
        // rule's dates keep their days (its weekdays and days of the month don't move), so that time wraps
        // within the day; the added dates go as far as the dragged one did. A series of listed dates alone has
        // no rule, and all its dates go as far.
        let seriesMinutes = storedMinutes(recur.dtstart);
        let ruleMinutes = !recur.freq ? minutes
            : (((seriesMinutes + minutes) % 1440) + 1440) % 1440 - seriesMinutes;
        recur.dtstart = shiftStored(recur.dtstart, ruleMinutes, moved.allDay);
        shiftListedDates(recur, ruleMinutes, minutes, moved.allDay, ev.extendedProps.recur);
        let payload = buildRecurringEventPayload(ev.id, ev.title, moved.allDay, extra, recur, moved.durationMs);
        removeFromGrid(ev);
        addAndPersist(payload);
        return;
    }
    if (scope === 'following') {
        let recur = adjustRecurForFollowing(ev, ev.extendedProps.recur, ev.allDay);
        recur.dtstart = toLocalInputValue(moved.start, moved.allDay);
        takeListedDatesFrom(ev, recur, moved.allDay);
        // built before the series is cut short, so a new part that fails to build leaves the series as it was
        addAndPersist(buildRecurringEventPayload(nextEventId(), ev.title, moved.allDay, extra, recur, moved.durationMs));
        truncateMasterSeries(ev);
        return;
    }
    excludeOccurrenceFromMaster(ev);
    addAndPersist(buildPlainEventPayload(nextEventId(), ev.title, moved.allDay, moved.start, moved.end, extra), ev.id);
}

// Built once, not per call - an Intl.DateTimeFormat is expensive to
// construct, and search rebuilds every result's meta line on every
// keystroke.
let DATE_FORMAT = new Intl.DateTimeFormat(APP_LOCALE, { weekday: 'short', month: 'short', day: 'numeric' });
let YEAR_DATE_FORMAT = new Intl.DateTimeFormat(APP_LOCALE, { weekday: 'short', month: 'short', day: 'numeric', year: 'numeric' });
let LONG_DATE_FORMAT = new Intl.DateTimeFormat(APP_LOCALE, { weekday: 'long', month: 'long', day: 'numeric', year: 'numeric' });
let PHONE_RANGE_FORMAT = new Intl.DateTimeFormat(APP_LOCALE, { month: 'short', day: 'numeric' });
let PHONE_RANGE_YEAR_FORMAT = new Intl.DateTimeFormat(APP_LOCALE, { month: 'short', day: 'numeric', year: 'numeric' });
let PHONE_RANGE_MONTHS_FORMAT = new Intl.DateTimeFormat(APP_LOCALE, { month: 'short', year: 'numeric' });
let TIME_FORMAT = new Intl.DateTimeFormat(APP_LOCALE, { hour: 'numeric', minute: '2-digit' });

// A date in a list that spans years, as mail and calendar apps write one: the year only when it is not
// this one - "Mon, Nov 23", "Wed, Jan 6, 2027".
function formatListDate(date) {
    return (date.getFullYear() === new Date().getFullYear() ? DATE_FORMAT : YEAR_DATE_FORMAT).format(date);
}

function formatPopoverTime(ev) {
    if (ev.allDay) {
        let lastDay = toFormEnd(ev.end || ev.start, true);
        if (toDateInputValue(lastDay) === toDateInputValue(ev.start)) {
            return LONG_DATE_FORMAT.format(ev.start) + ' · All day';
        }
        return LONG_DATE_FORMAT.formatRange(ev.start, lastDay) + ' · All day';
    }
    // the range never breaks: its spaces ("10:00 AM") are no-break ones,
    // and a word joiner follows the dash, after which a line may otherwise break
    let time = function (date) { return TIME_FORMAT.format(date).replace(/\s/g, '\u00a0'); };
    let end = ev.end || ev.start;
    if (toDateInputValue(end) !== toDateInputValue(ev.start)) {
        return LONG_DATE_FORMAT.format(ev.start) + ', ' + time(ev.start) + ' – '
            + LONG_DATE_FORMAT.format(end) + ', ' + time(end);
    }
    return LONG_DATE_FORMAT.format(ev.start) + ' · ' + time(ev.start)
        + '\u00a0–\u2060\u00a0' + time(end);
}

// Addresses in a description become links, http and https only. The text is
// whoever wrote the entry's, so it goes in as text nodes and nothing in it is
// read as markup.
function fillWithLinks(el, text) {
    el.textContent = '';
    // a bidi control ends one, so it can't reorder how the link reads
    let pattern = /https?:\/\/[^\s<>"\u202a-\u202e\u2066-\u2069]+/gi;
    let last = 0;
    let match;
    while ((match = pattern.exec(text)) !== null) {
        // the full stop or bracket that ends a sentence is not part of the
        // address; a closing bracket is, while the address opens one to match.
        // One pass from the end: a description can be any length.
        let url = match[0];
        let count = function (ch) { return url.split(ch).length - 1; };
        let unmatched = { ')': count(')') - count('('), ']': count(']') - count('[') };
        let end = url.length;
        for (; end > 0; end--) {
            let ch = url[end - 1];
            if ('.,;:!?'.indexOf(ch) !== -1) continue;
            if (!(unmatched[ch] > 0)) break;
            unmatched[ch]--;
        }
        url = url.slice(0, end);
        // one with a name or password in it is left as text: the host opens none
        if (!/^https?:\/\/[^\/?#@]+([\/?#]|$)/i.test(url)) continue;
        el.appendChild(document.createTextNode(text.slice(last, match.index)));
        let link = document.createElement('a');
        link.href = url;
        link.textContent = url;
        link.target = '_blank';
        link.rel = 'noopener noreferrer';
        // this frame may open no windows; the host asks first, then opens it
        link.addEventListener('click', function (e) {
            if (!hostSend({ type: 'openLink', url: url })) return;
            e.preventDefault();
            linkAskedAt = Date.now();
        });
        el.appendChild(link);
        last = match.index + url.length;
        pattern.lastIndex = last;
    }
    el.appendChild(document.createTextNode(text.slice(last)));
}

// Finds an event's current DOM element by id (data-search-event-id, set
// in eventDidMount below).
function findEventAnchorEl(id) {
    return document.querySelector('[data-search-event-id="' + CSS.escape(id) + '"]');
}

// Places a floating box (a popover, a row's menu, the date picker) against the
// control it belongs to: below when it fits, above when it doesn't, and always
// inside the window. Every one of them is position:fixed, so these are
// viewport coordinates.
function placeFloatingBox(box, anchorRect, gap, align) {
    let margin = 8;
    let below = anchorRect.bottom + gap;
    let above = anchorRect.top - box.offsetHeight - gap;
    let top = below + box.offsetHeight <= window.innerHeight - margin ? below
        : (above >= margin ? above : below);
    let left = align === 'right' ? anchorRect.right - box.offsetWidth
        : (align === 'center' ? anchorRect.left + anchorRect.width / 2 - box.offsetWidth / 2
           : anchorRect.left);
    box.style.top = Math.max(margin, Math.min(top, window.innerHeight - box.offsetHeight - margin)) + 'px';
    box.style.left = Math.max(margin, Math.min(left, window.innerWidth - box.offsetWidth - margin)) + 'px';
}

function positionPopover(anchorEl) {
    placeFloatingBox(popover, anchorEl.getBoundingClientRect(), 8, 'left');
}

function showEventPopover(ev, anchorEl) {
    popoverEvent = ev;
    popoverTitle.textContent = ev.title;
    popoverTime.textContent = formatPopoverTime(ev);

    let recur = ev.extendedProps.recur;
    popoverRepeatRow.style.display = recur ? '' : 'none';
    if (recur) popoverRepeat.textContent = describeRecur(recur);

    let location = ev.extendedProps.location;
    popoverLocationRow.style.display = location ? '' : 'none';
    if (location) popoverLocation.textContent = location;

    let reminder = ev.extendedProps.reminder;
    popoverReminderRow.style.display = reminder != null ? '' : 'none';
    if (reminder != null) popoverReminder.textContent = describeReminder(reminder);

    let cal = getCalendarById(ev.extendedProps.calendarId);
    popoverCalendarRow.style.display = cal ? '' : 'none';
    if (cal) {
        popoverCalendar.textContent = cal.name;
        popoverCalendarSwatch.style.backgroundColor = colorForCalendarId(cal.id);
    }

    let description = ev.extendedProps.description;
    popoverDescriptionRow.style.display = description ? '' : 'none';
    if (description) fillWithLinks(popoverDescription, description);

    // Each action asks its own question rather than the row asking one for all of them:
    // copying or mailing an entry changes nothing in anyone's store, so a reader keeps those.
    let writable = isEntryWritable(ev);
    popoverEditButton.style.display = writable ? '' : 'none';
    popoverDeleteButton.style.display = (writable && !isGuestSession) ? '' : 'none';
    popoverShareButton.style.display = isOursToShare(ev) ? '' : 'none';
    let anyAction = Array.prototype.some.call(popoverActions.querySelectorAll('button'),
        function (button) { return button.style.display !== 'none'; });
    popoverActions.style.display = anyAction ? '' : 'none';
    // See .event-popover.has-actions in calendar.css
    popover.classList.toggle('has-actions', anyAction);

    // Details opened over others, as a reminder can, move the outline to their own entry
    let previous = document.querySelector('.fc-event-selected');
    if (previous) previous.classList.remove('fc-event-selected');
    anchorEl.classList.add('fc-event-selected');
    popover.classList.add('open');
    // On a phone the details are a sheet over the page, modal as the dialogs
    // are: the keyboard goes into it and stays there until it closes, so
    // nothing it reaches is hidden under it (WCAG 2.4.11). On a short screen
    // the column scrolls under the details, and a Tab from them through the
    // page would scroll their entry away and close them: the keyboard goes
    // into them there too, unless someone is typing a search or at work in a
    // dialog as they open.
    let sheet = PHONE_NOW.matches;
    popover.setAttribute('aria-modal', String(sheet));
    if (sheet || (SHORT_SCREEN.matches && document.activeElement !== searchInput && openDialogs.length === 0)) {
        if (!popover.contains(document.activeElement)) popoverOpener = document.activeElement;
        popoverCloseButton.focus({ preventScroll: true });
    }
    positionPopover(anchorEl);
    // Re-position shortly after - FullCalendar's own row-height pass can
    // still settle the anchor after this synchronous call.
    setTimeout(function () {
        if (!popover.classList.contains('open')) return;
        positionPopover(anchorEl.isConnected ? anchorEl : (findEventAnchorEl(ev.id) || anchorEl));
    }, 0);
}

// The "+N" a hidden entry is counted in: its day's, or where a day has more than one, the one level with it
function moreLinkOf(entry) {
    let day = entry.closest('[data-date]');
    let links = day ? Array.from(day.querySelectorAll('[aria-haspopup="dialog"]')) : [];
    let box = entry.getBoundingClientRect();
    return links.find(function (link) {
        let r = link.getBoundingClientRect();
        return r.top < box.bottom && box.top < r.bottom;
    }) || links[0];
}

function hideEventPopover() {
    let selected = document.querySelector('.fc-event-selected');
    // The keyboard goes back to what had it. Once that can no longer take it - a search result once the
    // list closes - it goes to the entry, or to the entry's "+N" where there is no room to draw it. On a
    // short screen it goes without scrolling the column from the entry.
    if (popover.contains(document.activeElement) && popoverOpener) {
        [popoverOpener, selected, selected && moreLinkOf(selected)].some(function (el) {
            if (el) el.focus({ preventScroll: SHORT_SCREEN.matches });
            return el && document.activeElement === el;
        });
    }
    popoverOpener = null;
    popoverEvent = null;
    if (agendaPlace && agendaPlace.entry) agendaPlace = null;
    if (selected) selected.classList.remove('fc-event-selected');
    popover.classList.remove('open');
}

// --- Whole-calendar sweep ----------------------------------------------
// The grid holds only the months it has fetched, so search and export ask the
// host to walk the rest of the store. What comes back stays in memory for the
// session and never enters the grid: the store stays authoritative, and a
// swept hit navigates to its month to be rendered the usual way.

// How long a completed sweep is treated as current before another is worth
// running. Another device may have written in the meantime; re-sweeping
// replaces each month it re-reads, so entries deleted elsewhere disappear.
let SWEEP_FRESH_MS = 5 * 60 * 1000;

let searchIndex = [];
let sweepRequests = Object.create(null);
let nextSweepRequestId = 1;
let searchSweep = { running: false, finishedAt: 0, capped: false, failed: 0 };
let searchRerenderTimer = null;
let exportInFlight = null;
let pendingSearchJump = null;
let requestedEntryTimer = null;
let SEARCH_JUMP_TIMEOUT_MS = 15000;

function requestSweep(options) {
    let requestId = nextSweepRequestId++;
    sweepRequests[requestId] = { onBatch: options.onBatch || null, onDone: options.onDone || null };
    let sent = hostSend({ type: 'sweep', requestId: requestId, reason: options.reason,
        calendarName: options.calendarName == null ? null : options.calendarName });
    // Asked for before the host said hello - focusing the search box during a
    // slow start will do it. Forget the request rather than wait out the
    // session for a reply that was never asked for.
    if (!sent) delete sweepRequests[requestId];
    return sent;
}

// The host answers every request it accepts, so anything that arrives
// without a matching request is a reply this frame no longer has a use for -
// a walk left over from before a reload - and is dropped.
function handleSweepBatch(data) {
    let request = sweepRequests[data.requestId];
    if (!request || !request.onBatch) return;
    request.onBatch(data);
}

function handleSweepDone(data) {
    let request = sweepRequests[data.requestId];
    if (!request) return;
    delete sweepRequests[data.requestId];
    if (request.onDone) request.onDone(data);
}

// Dropped on every `load`: the host cancels its walks at the same moment,
// and stale entries would otherwise outlive the calendars they belong to.
// The request counter deliberately keeps climbing - restarting it would let a
// reply still in flight match a request made after the reset.
function resetSweepState() {
    searchIndex = [];
    sweepRequests = Object.create(null);
    searchSweep = { running: false, finishedAt: 0, capped: false, failed: 0 };
    exportInFlight = null;
    pendingSearchJump = null;
}

// A stored payload in the shape the grid's own events have, which is all
// both search rows and eventToIcsLines() need.
// `whole` keeps what an export needs and a search does not: the entry's original lines and
// the length of a repeating one. The search index holds every entry in the calendar at once,
// and carrying raw lines through it would cost megabytes to no end.
function eventShapeFromPayload(payload, calendarName, whole) {
    let extra = payload.extendedProps || {};
    return {
        id: payload.id,
        title: payload.title || '',
        allDay: !!payload.allDay,
        start: toStoredDate(payload.start),
        end: toStoredDate(payload.end),
        // A repeating entry has no start or end of its own - the rule and this are what say
        // how long each occurrence runs. Without it one read from the store writes itself
        // out as an entry that ends the moment it begins.
        duration: whole ? payload.duration : undefined,
        extendedProps: {
            calendarId: calendarName,
            location: extra.location || '',
            description: extra.description || '',
            status: extra.status || '',
            recur: extra.recur || null,
            // What the file said that this app has no field for - an organiser, attendees,
            // categories, anyone else's X- properties. Without it an entry read from the
            // store rather than from the grid exports as less than it is.
            sourceLines: whole ? extra.sourceLines : undefined
        }
    };
}

function toStoredDate(value) {
    if (value == null) return null;
    if (value instanceof Date) return value;
    let text = String(value);
    // A bare date is local midnight, not UTC - the rule the recurring path
    // already uses, or an all-day entry lands a day early west of Greenwich.
    return new Date(text.length === 10 ? text + 'T00:00' : text);
}

// Replaces the month wholesale rather than merging into it: a re-read after
// another device edited that month has to lose what that device deleted.
function indexSweptMonth(batch) {
    let records = [];
    forEachParsedEntry(batch.items, function (parsed, entry) {
        parsed.events.forEach(function (payload) {
            let shape = eventShapeFromPayload(payload, entry.calendarName);
            shape.yearMonth = batch.yearMonth;
            shape.haystack = (shape.title + ' ' + shape.extendedProps.location
                + ' ' + shape.extendedProps.description).toLowerCase();
            records.push(shape);
        });
    });
    searchIndex = searchIndex.filter(function (rec) {
        return rec.yearMonth !== batch.yearMonth || rec.extendedProps.calendarId !== batch.calendarName;
    }).concat(records);
}

// Runs at most one search sweep, and only when the last one is stale enough
// to be worth repeating - focusing the search box twenty times in a row must
// not send twenty walks.
function ensureSearchIndex() {
    if (searchSweep.running) return;
    if (searchSweep.finishedAt && Date.now() - searchSweep.finishedAt < SWEEP_FRESH_MS) return;
    searchSweep.capped = false;
    searchSweep.failed = 0;
    searchSweep.running = requestSweep({
        reason: 'search',
        onBatch: function (batch) {
            indexSweptMonth(batch);
            scheduleSearchRerender();
        },
        onDone: function (done) {
            searchSweep.running = false;
            // A refused or cancelled walk indexed nothing, so it must not
            // count as a fresh one - the next focus should try again.
            searchSweep.finishedAt = done.error ? 0 : Date.now();
            searchSweep.capped = !!done.capped;
            searchSweep.failed = done.failed || 0;
            scheduleSearchRerender();
        }
    });
}

// Batches land in quick succession; repainting the list on each one would
// fight the typing that opened it.
function scheduleSearchRerender() {
    if (searchRerenderTimer) return;
    searchRerenderTimer = setTimeout(function () {
        searchRerenderTimer = null;
        if (searchResults.classList.contains('open') && searchInput.value.trim()) {
            renderSearchResults(searchInput.value);
        }
    }, 250);
}

let MIN_SEARCH_QUERY_LENGTH = 2;

// allStoredEvents(), not calendar.getEvents(), so a recurring series stays
// searchable from months its occurrences aren't rendered in.
// Events and tasks together: an undated task is never on the grid, so
// search is the only way to reach it by name.
// Deliberately the same row shape as an event hit, with the task's own
// state instead of a date: a result list that mixed two layouts would read
// as two lists.
function taskSearchResult(task) {
    return searchResultRow({
        color: calendarColorFor(task.calendarId),
        title: task.title,
        struck: task.completed,
        badge: { title: 'Task', svg: '<path d="M5 12l5 5l9 -9"/>' },
        meta: task.completed ? 'Task · Done' : (formatTaskDue(task) || 'Task · No date'),
        onClick: function () {
            if (task.due) calendar.gotoDate(task.due);
            openTaskModal('edit', task);
        }
    });
}

// One row shape for an event hit and a task hit: a colour dot, the title, a
// badge for what kind of thing it is, and a line of context underneath.
function searchResultRow(row) {
    let item = document.createElement('button');
    item.type = 'button';
    item.className = 'search-result-item';
    let titleRow = document.createElement('div');
    titleRow.className = 'search-result-title-row';
    if (row.color) {
        let dot = document.createElement('span');
        dot.className = 'search-result-dot';
        dot.style.backgroundColor = row.color;
        titleRow.appendChild(dot);
    }
    let titleSpan = document.createElement('span');
    titleSpan.className = 'search-result-title';
    if (row.struck) titleSpan.classList.add('search-result-cancelled');
    titleSpan.textContent = row.title;
    titleRow.appendChild(titleSpan);
    if (row.badge) {
        let badge = document.createElement('span');
        badge.className = 'search-result-badge';
        badge.title = row.badge.title;
        badge.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">' + row.badge.svg + '</svg>';
        titleRow.appendChild(badge);
    }
    let metaRow = document.createElement('div');
    metaRow.className = 'search-result-meta';
    metaRow.textContent = row.meta;
    item.appendChild(titleRow);
    item.appendChild(metaRow);
    // Otherwise the "click outside closes popover" listener closes the
    // popover the jump just opened, on the same event.
    item.addEventListener('click', function (e) {
        e.stopPropagation();
        closeSearchResults();
        foldSearch();
        row.onClick();
    });
    return item;
}

function getSearchableEvents(query) {
    let q = query.trim().toLowerCase();
    if (q.length < MIN_SEARCH_QUERY_LENGTH) return [];
    let results = [];
    let matches = function (ev) {
        return (ev.title || '').toLowerCase().indexOf(q) !== -1
            || (ev.extendedProps.location || '').toLowerCase().indexOf(q) !== -1
            || (ev.extendedProps.description || '').toLowerCase().indexOf(q) !== -1;
    };
    let onGrid = Object.create(null);
    allStoredEvents().forEach(function (ev) {
        if (ev.extendedProps.isTask) return;
        onGrid[ev.id] = true;
        if (!matches(ev)) return;
        let jumpDate = ev.start || nearestRecurOccurrenceDate(ev.extendedProps.recur, ev.allDay, new Date());
        results.push({ event: ev, jumpDate: jumpDate, endDate: ev.end });
    });
    // Swept months the grid does not hold. The grid answers for the months it
    // has, because only those copies carry edits and deletions made here.
    searchIndex.forEach(function (rec) {
        if (onGrid[rec.id] || loadedYearMonths[rec.yearMonth]) return;
        // Matched against the folded copy made when the month was indexed:
        // the index runs to tens of thousands of entries, and re-lowercasing
        // three fields of each on every keystroke is work with no result.
        if (rec.haystack.indexOf(q) === -1) return;
        results.push({ event: rec, indexed: true, jumpDate: rec.start, endDate: rec.end });
    });
    // Hidden calendars are searched too, exactly as their events are: someone
    // searching by name is looking for the thing, not for whichever calendars
    // happen to be ticked. Opening a hit reveals its calendar again.
    tasks.forEach(function (task) {
        if ((task.title || '').toLowerCase().indexOf(q) === -1
            && (task.description || '').toLowerCase().indexOf(q) === -1) return;
        results.push({ task: task, jumpDate: task.due });
    });
    // What is still to come first, soonest at the top, then what has been, latest first: the list
    // starts at the next match. Today, and an entry still under way, count as to come. Undated
    // tasks have nothing to sort by, so they sit at the end rather than in the year 1970.
    let today = startOfToday();
    results.forEach(function (r) {
        r.group = !r.jumpDate ? 2 : (r.endDate ? r.endDate > today : r.jumpDate >= today) ? 0 : 1;
    });
    results.sort(function (a, b) {
        if (a.group !== b.group) return a.group - b.group;
        if (a.group === 2) return 0;
        return a.group === 0 ? a.jumpDate - b.jumpDate : b.jumpDate - a.jumpDate;
    });
    return results;
}

function formatSearchResultMeta(ev, jumpDate, cal) {
    // a series another app kept in a month's folder has no start of its own, so no date to show
    let parts = [];
    if (jumpDate) parts.push(formatListDate(jumpDate));
    if (jumpDate && !ev.allDay) parts.push(TIME_FORMAT.format(jumpDate));
    if (ev.extendedProps.location) parts.push(ev.extendedProps.location);
    if (cal) parts.push(cal.name);
    return parts.join(' · ');
}

function renderSearchResults(query) {
    searchResults.innerHTML = '';
    let trimmed = query.trim();
    if (!trimmed) {
        closeSearchResults();
        return;
    }
    searchResults.classList.add('open');
    if (trimmed.length < MIN_SEARCH_QUERY_LENGTH) {
        let hint = document.createElement('div');
        hint.className = 'search-empty';
        hint.textContent = 'Keep typing (' + MIN_SEARCH_QUERY_LENGTH + '+ characters)…';
        searchResults.appendChild(hint);
        return;
    }
    let matches = getSearchableEvents(query);
    if (!matches.length) {
        let empty = document.createElement('div');
        empty.className = 'search-empty';
        // "Nothing found" would be a lie while the earlier months are still
        // being read - they are exactly where an old event would be.
        empty.textContent = searchSweep.running ? 'Looking through earlier months…' : 'No matching events';
        searchResults.appendChild(empty);
        return;
    }
    let shown = matches.slice(0, 20);
    shown.forEach(function (match) {
        if (match.task) {
            searchResults.appendChild(taskSearchResult(match.task));
            return;
        }
        let ev = match.event;
        let cal = getCalendarById(ev.extendedProps.calendarId);
        searchResults.appendChild(searchResultRow({
            color: cal ? cal.color : null,
            title: ev.title,
            struck: ev.extendedProps.status === 'cancelled',
            badge: ev.extendedProps.recur ? { title: 'Recurring',
                svg: '<path d="M4 12v-3a3 3 0 0 1 3 -3h13m-3 -3l3 3l-3 3"/><path d="M20 12v3a3 3 0 0 1 -3 3h-13m3 3l-3 -3l3 -3"/>' } : null,
            meta: formatSearchResultMeta(ev, match.jumpDate, cal),
            onClick: function () {
                if (match.indexed) jumpToIndexedResult(ev, match.jumpDate);
                else jumpToSearchResult(ev, match.jumpDate);
            }
        }));
    });
    if (matches.length > shown.length)
        appendSearchNote((matches.length - shown.length) + ' more not shown. Keep typing to narrow the search.');
    appendSearchSweepNote();
}

// Says what the list does not cover, rather than letting a partial list read
// as the whole answer.
function appendSearchSweepNote() {
    let text = null;
    if (searchSweep.running) text = 'Still looking through earlier months…';
    else if (searchSweep.capped) text = 'Only the most recent months were searched.';
    else if (searchSweep.failed > 0) text = 'Some months could not be read.';
    if (text) appendSearchNote(text);
}

function appendSearchNote(text) {
    let note = document.createElement('div');
    note.className = 'search-empty';
    note.textContent = text;
    searchResults.appendChild(note);
}

// A swept hit is not on the grid, so there is nothing to open a popover on
// yet: navigate, and let the month arrive through the normal load path.
function jumpToIndexedResult(record, jumpDate) {
    let cal = getCalendarById(record.extendedProps.calendarId);
    if (cal && !cal.visible) {
        cal.visible = true;
        applyCalendarVisibility();
        renderCalendarList();
    }
    if (!jumpDate) return;
    pendingSearchJump = { id: record.id, at: Date.now() };
    setTimeout(resolvePendingSearchJump, SEARCH_JUMP_TIMEOUT_MS + 100);
    gotoDateWithTransition(jumpDate);
}

// Opens the popover once the month a swept hit lives in has arrived. If it
// never does - another device deleted it after the sweep read it - the list
// was showing something that is no longer there, and saying so beats leaving
// the click looking ignored.
function resolvePendingSearchJump() {
    if (!pendingSearchJump) return;
    let ev = calendar.getEventById(pendingSearchJump.id);
    if (ev) {
        let anchorEl = findEventAnchorEl(ev.id);
        pendingSearchJump = null;
        if (anchorEl) {
            bringIntoColumn(anchorEl);
            showEventPopover(ev, anchorEl);
        }
        return;
    }
    if (Date.now() - pendingSearchJump.at < SEARCH_JUMP_TIMEOUT_MS) return;
    pendingSearchJump = null;
    showToast('That event is no longer in the calendar');
}

// Navigates then opens the event's popover, then re-resolves to the
// nearest real instance (ev may be a recurring master with .start ===
// null before gotoDate() makes an occurrence exist).
function jumpToSearchResult(ev, jumpDate) {
    // A hidden calendar's events aren't in the DOM at all - re-enable so
    // findEventAnchorEl() below has something to find.
    if (!isCalendarVisible(ev.extendedProps.calendarId)) {
        getCalendarById(ev.extendedProps.calendarId).visible = true;
        applyCalendarVisibility();
        renderCalendarList();
    }
    gotoDateWithTransition(jumpDate);
    openPopoverNear(ev.id, jumpDate);
}

// On a short screen most of Month is below the column's fold, and details the app opens itself -
// from a search, a link or a reminder - are placed by their entry, so it is brought into view.
// The other views scroll inside themselves as well, the Agenda anywhere in its week and the Week
// and Day views from the morning, so it is brought into view there first, and the Agenda is not
// placed again under the details. A day's "+N" list closes first, as a tap beside it would: a
// scroll of the column closes it, and the click that does would close the details too.
function bringIntoColumn(el) {
    let list = document.querySelector('.pg-more-list:not([hidden])');
    if (list && !list.contains(el)) closeMoreList();
    agendaPlace = { entry: el.dataset.searchEventId };
    [calendar.view.type === 'dayGridMonth' ? null : scrollerOf(el), document.getElementById('main-column')]
        .forEach(function (column) {
            if (!column) return;
            let box = el.getBoundingClientRect(), view = column.getBoundingClientRect();
            if (box.top < view.top || box.bottom > view.bottom)
                column.scrollTop += (box.top + box.bottom) / 2 - (view.top + view.bottom) / 2;
        });
}

// Opens the occurrence nearest the date asked for, on the chip the grid drew for it. Says
// whether it found one: a grid that has not drawn that day yet has nothing to hang a
// popover off.
function openPopoverNear(id, at) {
    let instance = calendar.getEvents().filter(function (e) { return e.id === id; })
        .reduce(function (best, e) {
            return !best || Math.abs(e.start - at) < Math.abs(best.start - at) ? e : best;
        }, null) || calendar.getEventById(id);
    let anchorEl = findEventAnchorEl(id);
    if (!instance || !anchorEl) return false;
    bringIntoColumn(anchorEl);
    showEventPopover(instance, anchorEl);
    return true;
}

// A link to one entry is a link to that entry, not to whatever month it happens to fall in:
// go to its day and open its detail. The chip is drawn a moment after the grid moves, so
// this looks again rather than once - for ten seconds, which is a loaded machine's idea of
// a moment - and then gives up rather than waiting for ever.
function openLinkedEntry(id, tries) {
    let ev = calendar.getEventById(id);
    if (!ev) return;
    // A series has no start of its own until an occurrence exists, and the nearest one to
    // today is the one worth showing.
    let at = ev.start || new Date();
    if (!tries) gotoDateWithTransition(at);
    if (openPopoverNear(id, at)) return;
    if ((tries || 0) < 100) setTimeout(function () { openLinkedEntry(id, (tries || 0) + 1); }, 100);
}

// An entry the host was asked to show, from a reminder on the phone: go to the occurrence and
// open its detail. Its month arrives after the grid moves, so this looks again until the chip
// is drawn, for long enough that a slow store still gets there, and then says it is gone.
function showRequestedEntry(id, at, tries, reread) {
    // one asked for before it and still looked for would open over it
    clearTimeout(requestedEntryTimer);
    let task = getTaskById(id);
    // the task's own day: a reminder gives an all-day one's in UTC, which can be the day before here
    if (!tries || task) gotoDateWithTransition(task && task.due || at);
    // A form open by then is left as by its Cancel, which asks first if something was typed.
    let form = document.querySelector('#event-modal-backdrop.open, #task-modal-backdrop.open');
    if (form && (task || findEventAnchorEl(id))) {
        leaveForm(form, function () { closeModal(); closeTaskModal(); showRequestedEntry(id, at, tries, reread); });
        return;
    }
    // A task's detail is its own dialog, as from its chip or a search: the popover's actions are an event's.
    if (task) {
        hideEventPopover();
        closeSearchResults();
        foldSearch();
        closeGotoDatePicker();
        closeEmailChoice();
        openTaskModal('edit', task);
        return;
    }
    let ev = calendar.getEventById(id);
    let cal = ev ? getCalendarById(ev.extendedProps.calendarId) : null;
    if (cal && !cal.visible) {
        cal.visible = true;
        applyCalendarVisibility();
        renderCalendarList();
    }
    if (!form && openPopoverNear(id, at)) return;
    // Not here, with nothing more on its way: made elsewhere since this was read, and the phone's own
    // sync had it first. The store is read again, once, unless that would land under a dialog.
    if (!ev && !reread && !pendingLoadBuckets && !openDialogs.length
            && !Object.values(loadedYearMonths).includes('asked')) {
        requestRefresh();
        reread = true;
        tries = 0;
    }
    if ((tries || 0) * 100 < SEARCH_JUMP_TIMEOUT_MS || pendingLoadBuckets) {
        requestedEntryTimer = setTimeout(function () { showRequestedEntry(id, at, (tries || 0) + 1, reread); }, 100);
        return;
    }
    if (!ev) showToast('That entry can\'t be found in the calendar');
}

function closeSearchResults() {
    searchResults.classList.remove('open');
}

function clearSearch() {
    searchInput.value = '';
    searchResults.innerHTML = '';
    closeSearchResults();
    searchClearButton.classList.remove('visible');
}

// --- Multi-calendar: create/rename/recolor/delete, show/hide filtering ---

function getCalendarById(id) {
    return calendars.find(function (c) { return c.id === id; });
}

// Where a new or imported event lands. Our own calendars come first: a
// calendar a friend let us write to is somewhere to put an event on purpose,
// never somewhere for one to end up by default.
// Null until the host's first `load` has populated the list.
function defaultCalendarId() {
    let own = calendars.find(function (c) { return !c.readOnly && isOwnCalendar(c); });
    if (own) return own.id;
    let writable = calendars.find(function (c) { return !c.readOnly; });
    return writable ? writable.id : null;
}

function isCalendarWritable(calendarId) {
    if (isGuestSession) return linkWritable;
    // Nothing to write into. A session with calendars can still hold an entry that names
    // none, and the dialog used to test for that itself.
    if (calendarId == null) return false;
    let cal = getCalendarById(calendarId);
    return !cal || !cal.readOnly;
}

function isCalendarVisible(calendarId) {
    let cal = getCalendarById(calendarId);
    return !cal || cal.visible;
}

// Uses FullCalendar's own per-event `display` property, not CSS, so
// hidden events are excluded from layout (e.g. "+N more" counts).
// FullCalendar re-renders on every single change, so a loop over hundreds of
// events costs hundreds of renders. batchRendering collapses each of these
// passes into one - the difference between a month's load being instant and
// a year's worth of events locking the view up.
function applyCalendarVisibility() {
    calendar.batchRendering(function () {
        calendar.getEvents().forEach(function (ev) {
            let display = isCalendarVisible(ev.extendedProps.calendarId) ? 'auto' : 'none';
            // Only what changes: a set is a change to the grid's store even when the value
            // is the same, and this runs over every event for every bucket a load brings.
            if (ev.display !== display) ev.setProp('display', display);
        });
    });
    // Putting a calendar away silences it as well as hiding it, so the
    // schedule follows the ticks. Coalesced, so a load's several calls cost
    // one message.
    scheduleReminders();
}

function applyCalendarColor(calendarId) {
    let cal = getCalendarById(calendarId);
    if (!cal) return;
    calendar.batchRendering(function () {
        calendar.getEvents().forEach(function (ev) {
            if (ev.extendedProps.calendarId !== calendarId) return;
            ev.setProp('color', cal.color);
        });
    });
    document.querySelectorAll('[data-search-event-id]').forEach(function (el) {
        let ev = calendar.getEventById(el.dataset.searchEventId);
        if (ev && ev.extendedProps.calendarId === calendarId) paintEventInk(el, cal.color);
    });
}

function renderCalendarSelectOptions(selectedId, target) {
    let select = target || calendarSelectInput;
    select.innerHTML = '';
    calendars.forEach(function (cal) {
        // Read-only calendars aren't a valid save target, except the
        // item's own current one (so its name still shows while editing).
        if (cal.readOnly && cal.id !== selectedId) return;
        let option = document.createElement('option');
        option.value = cal.id;
        option.textContent = cal.name;
        select.appendChild(option);
    });
    select.value = selectedId || defaultCalendarId() || '';
}

// Every trigger of a .calendar-menu, so closing can reset their state in
// one place instead of each opener remembering to.
let MENU_TRIGGER_SELECTOR = '#toolbar-add-button, #overflow-menu-button, #view-menu-button, .calendar-menu-button';

// The calendar list scrolls on its own, which would clip a menu drawn inside
// it, so a row's menu spends the time it is open on the body, anchored to the
// button it belongs to. So does the phone's view menu, which FullCalendar's
// toolbar would clip. The utility bar's menus stay where they are.
function openCalendarRowMenu(menu, button) {
    menu.homeRow = menu.parentElement;
    document.body.appendChild(menu);
    menu.classList.add('open');
    menu.style.position = 'fixed';
    // clear of the mobile drawer (1100), which it is no longer a child of
    menu.style.zIndex = '1120';
    menu.style.right = 'auto';
    placeFloatingBox(menu, button.getBoundingClientRect(), 4, 'right');
}

function closeAllCalendarMenus() {
    let focusBack = viewMenu.contains(document.activeElement);
    document.querySelectorAll('.calendar-menu.open').forEach(function (menu) {
        menu.classList.remove('open');
        if (!menu.homeRow) return;
        menu.homeRow.appendChild(menu);
        menu.homeRow = null;
        menu.style.position = menu.style.top = menu.style.left = menu.style.right =
            menu.style.zIndex = '';
    });
    document.querySelectorAll(MENU_TRIGGER_SELECTOR).forEach(function (trigger) {
        trigger.setAttribute('aria-expanded', 'false');
    });
    if (focusBack) viewMenuButton.focus();
}

// The account's first calendar can't be deleted, so it is the one that can be emptied: every
// event and task in it goes, and the calendar - its name, colour and sharing - stays. The host
// asks before it acts, as it does for a delete, and reads the store again once it is done, so
// nothing is taken off the grid here.
function emptyCalendar(id) {
    let cal = getCalendarById(id);
    if (!cal || !cal.primary || !isOwnCalendar(cal) || !isCalendarWritable(cal.id)) return;
    let date = calendar.getDate();
    hostSend({ type: 'emptyCalendar', calendarName: cal.name, year: date.getFullYear(), month: date.getMonth() + 1 });
}

// Defensive backstop - Delete isn't even rendered for these (see
// renderCalendarList()).
// The host owns the confirm dialog and the directory removal; the local
// list is only updated once it confirms via respondDeleteCalendar.
function deleteCalendar(id) {
    let cal = getCalendarById(id);
    if (!cal || cal.primary || cal.readOnly) return;
    // The host asks before it acts - its own dialog, outside the frame - so
    // there is no question here as well.
    hostSend({ type: 'deleteCalendar', calendarName: cal.name, id: cal.id });
}

function renderCalendarList() {
    // a menu parked on the body (see openCalendarRowMenu) belongs to a row
    // that is about to be replaced
    closeAllCalendarMenus();
    calendarListEl.innerHTML = '';
    calendars.forEach(function (cal) {
        let item = document.createElement('div');
        item.className = 'calendar-list-item';

        let checkbox = document.createElement('input');
        checkbox.type = 'checkbox';
        checkbox.checked = cal.visible;
        checkbox.style.accentColor = cal.color;
        checkbox.setAttribute('aria-label', 'Show ' + cal.name);
        checkbox.addEventListener('change', function () {
            cal.visible = checkbox.checked;
            applyCalendarVisibility();
            renderTaskList();
        });

        let name = document.createElement('span');
        name.className = 'calendar-list-name';
        name.textContent = cal.name;
        name.title = cal.name;

        item.appendChild(checkbox);
        item.appendChild(name);

        if (cal.readOnly) {
            let badge = document.createElement('span');
            badge.className = 'calendar-readonly-badge';
            badge.title = 'Shared with you (read-only)';
            badge.innerHTML = '<svg xmlns="http://www.w3.org/2000/svg" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M5 13a2 2 0 0 1 2 -2h10a2 2 0 0 1 2 2v6a2 2 0 0 1 -2 2h-10a2 2 0 0 1 -2 -2v-6"/><path d="M11 16a1 1 0 1 0 2 0a1 1 0 0 0 -2 0"/><path d="M8 11v-4a4 4 0 1 1 8 0v4"/></svg>';
            item.appendChild(badge);
        }

        // Menu is always shown (Export is read-only); Edit/Share/Delete
        // are added below only when this specific calendar is writable.
        let menuButton = document.createElement('button');
        menuButton.type = 'button';
        menuButton.className = 'calendar-menu-button';
        menuButton.setAttribute('aria-label', cal.name + ' calendar options');
        menuButton.setAttribute('aria-expanded', 'false');
        menuButton.title = 'Options';
        menuButton.innerHTML = '<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M11 12a1 1 0 1 0 2 0a1 1 0 1 0 -2 0"/><path d="M11 19a1 1 0 1 0 2 0a1 1 0 1 0 -2 0"/><path d="M11 5a1 1 0 1 0 2 0a1 1 0 1 0 -2 0"/></svg>';

        let menu = document.createElement('div');
        menu.className = 'calendar-menu';

        // Renaming a calendar and passing it on are both the owner's, even when they have
        // let us write entries into it. The one the account came with is no exception.
        if (isCalendarWritable(cal.id) && isOwnCalendar(cal)) {
            let editBtn = document.createElement('button');
            editBtn.type = 'button';
            editBtn.innerHTML = '<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 20h4l10.5 -10.5a2.828 2.828 0 1 0 -4 -4l-10.5 10.5v4"/><path d="M13.5 6.5l4 4"/></svg> Edit';
            editBtn.addEventListener('click', function () {
                closeAllCalendarMenus();
                closeSidebar();
                openCalendarModal('edit', cal);
            });
            menu.appendChild(editBtn);

            let shareBtn = document.createElement('button');
            shareBtn.type = 'button';
            shareBtn.innerHTML = '<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0"/><path d="M15 6a3 3 0 1 0 6 0a3 3 0 1 0 -6 0"/><path d="M15 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0"/><path d="M8.7 10.7l6.6 -3.4"/><path d="M8.7 13.3l6.6 3.4"/></svg> Share';
            shareBtn.addEventListener('click', function () {
                closeAllCalendarMenus();
                closeSidebar();
                requestShare({ target: 'calendar', calendarName: cal.name }, cal.name);
            });
            menu.appendChild(shareBtn);
        }

        let exportBtn = document.createElement('button');
        exportBtn.type = 'button';
        exportBtn.innerHTML = '<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2 -2v-2"/><path d="M7 11l5 5l5 -5"/><path d="M12 4l0 12"/></svg> Export';
        exportBtn.addEventListener('click', function () {
            closeAllCalendarMenus();
            exportCalendarAsIcs(cal.id);
        });
        menu.appendChild(exportBtn);

        if (isCalendarWritable(cal.id) && !cal.primary) {
            let deleteBtn = document.createElement('button');
            deleteBtn.type = 'button';
            deleteBtn.className = 'danger';
            deleteBtn.innerHTML = '<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 7l16 0"/><path d="M10 11l0 6"/><path d="M14 11l0 6"/><path d="M5 7l1 12a2 2 0 0 0 2 2h8a2 2 0 0 0 2 -2l1 -12"/><path d="M9 7v-3a1 1 0 0 1 1 -1h4a1 1 0 0 1 1 1v3"/></svg> Delete';
            deleteBtn.addEventListener('click', function () {
                closeAllCalendarMenus();
                deleteCalendar(cal.id);
            });
            menu.appendChild(deleteBtn);
        }

        if (isCalendarWritable(cal.id) && isOwnCalendar(cal) && cal.primary) {
            let emptyBtn = document.createElement('button');
            emptyBtn.type = 'button';
            emptyBtn.className = 'danger';
            emptyBtn.innerHTML = '<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M19 20h-10.5l-4.21 -4.3a1 1 0 0 1 0 -1.41l10 -10a1 1 0 0 1 1.41 0l5 5a1 1 0 0 1 0 1.41l-9.2 9.3"/><path d="M18 13.3l-6.3 -6.3"/></svg> Empty';
            emptyBtn.addEventListener('click', function () {
                closeAllCalendarMenus();
                closeSidebar();
                emptyCalendar(cal.id);
            });
            menu.appendChild(emptyBtn);
        }

        menuButton.addEventListener('click', function (e) {
            e.stopPropagation();
            let wasOpen = menu.classList.contains('open');
            closeAllCalendarMenus();
            if (wasOpen) return;
            openCalendarRowMenu(menu, menuButton);
            menuButton.setAttribute('aria-expanded', 'true');
        });

        item.appendChild(menuButton);
        item.appendChild(menu);

        // Clicking anywhere in the row toggles visibility, not just the
        // checkbox - a bigger target for something done often.
        // menuButton's own handler already stops its clicks reaching
        // here; .calendar-menu's buttons don't, hence the explicit guard.
        item.addEventListener('click', function (e) {
            if (e.target === checkbox) return;
            if (e.target.closest('.calendar-menu')) return;
            checkbox.checked = !checkbox.checked;
            cal.visible = checkbox.checked;
            applyCalendarVisibility();
        });

        calendarListEl.appendChild(item);
    });
}

let editingCalendarId = null;

// The trigger holds the colour - any colour, including one a calendar arrived
// with from another client, which a fixed palette could not represent. The
// swatches beside it are shortcuts that write into it, never a second answer
// to read at save time. Nothing downstream cares which was used: the ink on
// an entry is computed from the colour itself.
function selectedCalendarColor() {
    return calendarColorCustom.dataset.color || DEFAULT_CALENDAR_COLOR;
}

function showCalendarColor(color) {
    let hex = normalisedHexColor(color) || DEFAULT_CALENDAR_COLOR;
    calendarColorCustom.dataset.color = hex;
    calendarColorCustom.style.backgroundColor = hex;
    calendarColorCustom.setAttribute('aria-label', 'Colour ' + hex + ', choose another');
    calendarColorValue.textContent = hex;
}


// --- Colour picker ------------------------------------------------------
// The app's own, rather than input[type=color]: that hands the choice to the
// browser's colour dialog, which on Android is eight fixed colours with the
// actual picker behind a "Custom" link. Held as HSV while it is open because
// that is what the two controls set; committed as hex like everything else.
let colorDraft = { h: 0, s: 0, v: 0 };

function clamp01(value) {
    return value < 0 ? 0 : (value > 1 ? 1 : value);
}

function openColorPicker() {
    // Focused first so closing hands the keyboard back to the trigger,
    // whether the picker was opened by pointer or from the keyboard.
    calendarColorCustom.focus();
    colorDraft = rgbToHsv(hexToRgb(selectedCalendarColor()) || hexToRgb(DEFAULT_CALENDAR_COLOR));
    renderColorPicker(true);
    openDialog(colorModalBackdrop, colorField);
}

function closeColorPicker() {
    closeDialog(colorModalBackdrop);
}

// `withHexText` is false while the hex field itself is being typed in -
// rewriting the text under the caret would fight the typing.
function renderColorPicker(withHexText) {
    let hex = hexFromRgb(hsvToRgb(colorDraft));
    colorField.style.setProperty('--color-field-hue', hexFromRgb(hsvToRgb({ h: colorDraft.h, s: 1, v: 1 })));
    colorFieldThumb.style.left = (colorDraft.s * 100) + '%';
    colorFieldThumb.style.top = ((1 - colorDraft.v) * 100) + '%';
    colorFieldThumb.style.backgroundColor = hex;
    colorHue.value = String(Math.round(colorDraft.h));
    colorPreview.style.backgroundColor = hex;
    if (withHexText) colorHexInput.value = hex;
}

function pickFromColorField(e) {
    let box = colorField.getBoundingClientRect();
    colorDraft.s = clamp01((e.clientX - box.left) / box.width);
    colorDraft.v = 1 - clamp01((e.clientY - box.top) / box.height);
    renderColorPicker(true);
}

colorField.addEventListener('pointerdown', function (e) {
    colorField.setPointerCapture(e.pointerId);
    pickFromColorField(e);
});

colorField.addEventListener('pointermove', function (e) {
    if (colorField.hasPointerCapture(e.pointerId)) pickFromColorField(e);
});

// The field is a two-dimensional control, so it answers the arrow keys the
// way the hue slider beside it already does.
colorField.addEventListener('keydown', function (e) {
    let step = e.shiftKey ? 0.1 : 0.02;
    if (e.key === 'ArrowLeft') colorDraft.s = clamp01(colorDraft.s - step);
    else if (e.key === 'ArrowRight') colorDraft.s = clamp01(colorDraft.s + step);
    else if (e.key === 'ArrowUp') colorDraft.v = clamp01(colorDraft.v + step);
    else if (e.key === 'ArrowDown') colorDraft.v = clamp01(colorDraft.v - step);
    else return;
    e.preventDefault();
    renderColorPicker(true);
});

colorHue.addEventListener('input', function () {
    colorDraft.h = parseInt(colorHue.value, 10) || 0;
    renderColorPicker(true);
});

colorHexInput.addEventListener('input', function () {
    let rgb = hexToRgb(colorHexInput.value);
    if (rgb == null) return;
    colorDraft = rgbToHsv(rgb);
    renderColorPicker(false);
});

// Typed shorthand ("#abc") or nonsense is settled when the field is left,
// rather than being rejected keystroke by keystroke.
colorHexInput.addEventListener('blur', function () {
    renderColorPicker(true);
});

calendarColorCustom.addEventListener('click', openColorPicker);
colorCancelButton.addEventListener('click', closeColorPicker);

// Clicking away from the picker leaves the calendar dialog that opened it
// exactly as it was, like every other backdrop here.
colorModalBackdrop.addEventListener('click', function (e) {
    if (e.target === colorModalBackdrop) closeColorPicker();
});

colorApplyButton.addEventListener('click', function () {
    showCalendarColor(hexFromRgb(hsvToRgb(colorDraft)));
    closeColorPicker();
});



function hexFromRgb(rgb) {
    let part = function (n) { return (n < 16 ? '0' : '') + n.toString(16); };
    return '#' + part(rgb.r) + part(rgb.g) + part(rgb.b);
}

// Anything stored or typed elsewhere reaches this before it is shown or sent:
// the colour ends up in a stylesheet and in a file other clients read.
function normalisedHexColor(value) {
    let rgb = hexToRgb(value);
    return rgb == null ? null : hexFromRgb(rgb);
}

// The picker works in hue/saturation/brightness because that is what its two
// controls are; everything outside it speaks hex.
function rgbToHsv(rgb) {
    let r = rgb.r / 255, g = rgb.g / 255, b = rgb.b / 255;
    let max = Math.max(r, g, b), min = Math.min(r, g, b);
    let span = max - min;
    let h = 0;
    if (span !== 0) {
        if (max === r) h = ((g - b) / span) % 6;
        else if (max === g) h = (b - r) / span + 2;
        else h = (r - g) / span + 4;
        h *= 60;
        if (h < 0) h += 360;
    }
    return { h: h, s: max === 0 ? 0 : span / max, v: max };
}

function hsvToRgb(hsv) {
    let c = hsv.v * hsv.s;
    let x = c * (1 - Math.abs(((hsv.h / 60) % 2) - 1));
    let m = hsv.v - c;
    let sector = [[c, x, 0], [x, c, 0], [0, c, x], [0, x, c], [x, 0, c], [c, 0, x]];
    let rgb = sector[Math.min(5, Math.floor(hsv.h / 60) % 6)];
    return { r: Math.round((rgb[0] + m) * 255),
             g: Math.round((rgb[1] + m) * 255),
             b: Math.round((rgb[2] + m) * 255) };
}

// --- Dialogs ---
// Every modal opens and closes through this pair, which gives them the
// same keyboard behaviour as the dialogs in the rest of Peergos (web-ui's
// DialogClose component): Tab stays inside the dialog on top, and closing
// hands the keyboard back to whatever opened it. Escape is not here - it
// belongs to closeTopmostOverlay() below, which also knows about the
// popover, the menus and the mobile drawer.
let openDialogs = [];

const DIALOG_FOCUSABLE = 'a[href], button:not([disabled]), input:not([disabled]),'
    + ' select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

function onDialogTab(e) {
    if (e.key !== 'Tab' || openDialogs.length === 0) return;
    keepTabIn(e, openDialogs[openDialogs.length - 1].dialog);
}

function keepTabIn(e, dialog) {
    // getClientRects() drops the fields the form hides for the current
    // shape of the event (the repeat details, the all-day times).
    let items = Array.prototype.filter.call(dialog.querySelectorAll(DIALOG_FOCUSABLE),
        function (el) { return el.getClientRects().length > 0; });
    if (items.length === 0) return;
    let edge = e.shiftKey ? items[0] : items[items.length - 1];
    if (document.activeElement === edge || !dialog.contains(document.activeElement)) {
        e.preventDefault();
        (e.shiftKey ? items[items.length - 1] : items[0]).focus();
    }
}

// Title, place and a task's title are one line each in the file, but a long
// one wraps on screen rather than scrolling sideways out of sight. Enter
// still saves, as it did in a one-line field, and a pasted line break
// becomes a space.
function fitOneLine(area) {
    area.style.height = 'auto';
    area.style.height = (area.scrollHeight + area.offsetHeight - area.clientHeight) + 'px';
}

document.querySelectorAll('textarea.one-line').forEach(function (area) {
    area.addEventListener('keydown', function (e) {
        // Safari's Enter that ends a composition has isComposing false, keyCode 229
        if (e.key !== 'Enter' || e.isComposing || e.keyCode === 229) return;
        e.preventDefault();
        let save = area.form && area.form.querySelector('button[type="submit"]');
        if (save && !save.disabled && save.style.display !== 'none') save.click();
    });
    area.addEventListener('input', function () {
        if (/[\r\n]/.test(area.value)) {
            let caret = area.selectionStart;
            let before = area.value.slice(0, caret).replace(/[\r\n]+/g, ' ');
            area.value = before + area.value.slice(caret).replace(/[\r\n]+/g, ' ');
            area.setSelectionRange(before.length, before.length);
        }
        fitOneLine(area);
    });
});

// A date field shows the date written out - "Mon 7 Dec 2026" - over the
// browser's numeric one, whose order differs from one country to the next.
// The field underneath still takes the typing and opens the picker; its own
// digits come back while a keyboard is in it (calendar.css).
function showDateText(input) {
    let text = input.parentElement.querySelector('.date-text');
    // a year typed past four digits is no date yet
    let date = input.value ? dateFromInputValue(input.value) : null;
    text.textContent = date && !isNaN(date) ? YEAR_DATE_FORMAT.format(date) : '';
    input.parentElement.classList.toggle('has-date', !!text.textContent);
}

document.querySelectorAll('.date-field input').forEach(function (input) {
    input.addEventListener('input', function () { showDateText(input); });
    input.addEventListener('change', function () { showDateText(input); });
});

function openDialog(backdrop, initialFocus) {
    // Opening one that is already up - a second import summary arriving from
    // the host, say - must not stack a second entry, or the one close would
    // leave it on the list and the trap armed over a hidden dialog.
    if (backdrop.classList.contains('open')) return;
    let dialog = backdrop.querySelector('.event-modal');
    if (openDialogs.length === 0) document.addEventListener('keydown', onDialogTab, true);
    openDialogs.push({ backdrop: backdrop, dialog: dialog, opener: document.activeElement });
    backdrop.classList.add('open');
    dialog.querySelectorAll('textarea.one-line').forEach(function (area) {
        // one from a file can hold a line break, which a one-line field never kept
        area.value = area.value.replace(/[\r\n]+/g, ' ');
        fitOneLine(area);
    });
    dialog.querySelectorAll('.date-field input').forEach(showDateText);
    // Focus lands on the first field where there is one to fill in, and on
    // the dialog itself otherwise - either way inside it, so the keyboard
    // is useful straight away and screen readers announce the dialog.
    (initialFocus || dialog).focus();
}

function closeDialog(backdrop) {
    backdrop.classList.remove('open');
    let at = openDialogs.findIndex(function (d) { return d.backdrop === backdrop; });
    if (at === -1) return;
    let opener = openDialogs[at].opener;
    openDialogs.splice(at, 1);
    if (openDialogs.length === 0) document.removeEventListener('keydown', onDialogTab, true);
    if (opener != null && opener.isConnected && typeof opener.focus === 'function') opener.focus();
    // A dialog is hidden on close, not removed, so focus can still be sitting
    // inside it - when there was nothing focusable to go back to (opened from
    // a menu that has since closed, say), hand it to the document instead of
    // leaving it on markup nobody can see.
    if (document.activeElement != null && backdrop.contains(document.activeElement))
        document.activeElement.blur();
}

function openCalendarModal(mode, cal) {
    let editing = mode === 'edit';
    editingCalendarId = editing ? cal.id : null;
    calendarModalHeading.textContent = editing ? 'Edit calendar' : 'New calendar';
    calendarNameInput.value = editing ? cal.name : '';
    // A new calendar arrives on a random colour and an existing one on its
    // own; either way that is where the picker opens.
    showCalendarColor(editing ? cal.color : randomCalendarColor());
    calendarDeleteButton.style.display = (editing && !cal.primary) ? '' : 'none';
    // where the first calendar, which has no Delete, offers to be emptied instead
    calendarEmptyButton.style.display = (editing && cal.primary && isOwnCalendar(cal)) ? '' : 'none';
    // Opened from inside the sidebar, which on mobile is a drawer with a
    // higher z-index than the modal - it would otherwise stay open on top
    // of it. No-op on desktop (never .open).
    closeSidebar();
    openDialog(calendarModalBackdrop, calendarNameInput);
}

function closeCalendarModal() {
    closeDialog(calendarModalBackdrop);
    editingCalendarId = null;
}

// Generic confirm dialog, not scoped to calendar deletion specifically.
let pendingConfirmAction = null;

function openConfirmModal(message, onConfirm, okLabel) {
    confirmModalMessage.textContent = message;
    confirmOkButton.textContent = okLabel || 'Delete';
    pendingConfirmAction = onConfirm;
    openDialog(confirmModalBackdrop);
}

function closeConfirmModal() {
    closeDialog(confirmModalBackdrop);
    pendingConfirmAction = null;
}

// Purely informational (no onConfirm/Cancel) - openConfirmModal()'s OK
// button is styled for a destructive action, doesn't fit here.
function openImportSummaryModal(message) {
    importSummaryMessage.textContent = message;
    openDialog(importSummaryModalBackdrop);
}

function closeImportSummaryModal() {
    closeDialog(importSummaryModalBackdrop);
}


// --- Sharing ---
// Privileged: the frame asks for the host's own share dialog and takes no part
// in what happens there. Naming a recipient or an access level from in here
// would let sandboxed code grant access without the user ever seeing it.
function requestShare(target, displayName) {
    closeSidebar();
    hostSend(Object.assign({ type: 'openShare', displayName: displayName }, target));
}

// Deleting an event is irreversible and one tap away, so it always asks
// first - same in-app dialog the calendar delete uses.
function confirmDeleteEvent(ev, onConfirm) {
    let title = ev.title ? '"' + ev.title + '"' : 'this event';
    openConfirmModal('Delete ' + title + '? This cannot be undone.', onConfirm);
}

function performScopedDelete(ev, scope) {
    if (scope === 'this' && ev.extendedProps.recur) {
        excludeOccurrenceFromMaster(ev);
    } else if (scope === 'following' && ev.extendedProps.recur) {
        truncateMasterSeries(ev);
    } else {
        removeAndPersist(ev);
    }
}

// A tap isn't over when the handler that opens the modal runs: for touch,
// dateClick fires on touchend and the browser still has that gesture's
// trailing mousedown/mouseup/click to deliver. Those hit-test against
// whatever now sits under the point that was tapped - on a phone the
// modal covers the screen, so it's usually one of its <select>s, which
// pops its native dropdown with the user never having touched it.
//
// The trailing events are recognised by point and time and cancelled
// here. Deliberately nothing more: the triggering gesture's own events
// are left alone (FullCalendar is still mid-gesture on them), and so is
// the modal's hit-testing - taking the modal out of hit-testing instead
// only sends the trailing click through to the backdrop, whose
// click-outside listener then closes the modal that just opened.
let TAP_TAIL_MS = 400;
let TAP_TAIL_RADIUS = 32;
let lastPointerPoint = { x: 0, y: 0, time: 0 };
let modalTapGuard = { x: 0, y: 0, time: 0 };

function recordPointerPoint(e) {
    let p = e.changedTouches ? e.changedTouches[0] : e;
    if (p) lastPointerPoint = { x: p.clientX, y: p.clientY, time: Date.now() };
}

// Passive: these only read the gesture, they can't cancel any part of it.
['pointerdown', 'pointerup', 'touchstart', 'touchend'].forEach(function (type) {
    document.addEventListener(type, recordPointerPoint, { capture: true, passive: true });
});

// Arms only when the modal is opening out of a gesture still in flight -
// a modal opened from the keyboard has no trailing events to guard against.
function armModalTapGuard() {
    let now = Date.now();
    modalTapGuard = (now - lastPointerPoint.time <= TAP_TAIL_MS)
        ? { x: lastPointerPoint.x, y: lastPointerPoint.y, time: now }
        : { x: 0, y: 0, time: 0 };
}

function isModalTapTail(e) {
    if (!modalTapGuard.time || Date.now() - modalTapGuard.time > TAP_TAIL_MS) return false;
    // A keyboard-triggered click reports no click count and (0, 0).
    if (e.type === 'click' && !e.detail) return false;
    if (!modalBackdrop.classList.contains('open') || !modalBackdrop.contains(e.target)) return false;
    let dx = e.clientX - modalTapGuard.x;
    let dy = e.clientY - modalTapGuard.y;
    return dx * dx + dy * dy <= TAP_TAIL_RADIUS * TAP_TAIL_RADIUS;
}

['pointerdown', 'mousedown', 'mouseup', 'click'].forEach(function (type) {
    document.addEventListener(type, function (e) {
        if (!isModalTapTail(e)) return;
        e.preventDefault();
        e.stopPropagation();
    }, true);
});

// Backstop for browsers that open a dropdown off the tap itself rather
// than off a cancellable mouse event: nothing else focuses a select this
// soon after the modal opens, so this focus is always the stray tap.
document.addEventListener('focusin', function (e) {
    if (!modalTapGuard.time || Date.now() - modalTapGuard.time > TAP_TAIL_MS) return;
    if (e.target.tagName !== 'SELECT' || !modalBackdrop.contains(e.target)) return;
    e.target.blur();
    titleInput.focus();
}, true);

// The rule a new event's dialog was filled in from, by Duplicate: saved unchanged, its text
// is written as it was, as an edited series' is.
let prefillRecur = null;

function openModal(mode, opts) {
    editingEvent = mode === 'edit' ? opts.event : null;
    prefillRecur = null;
    editScope = opts.scope || 'all';
    modalHeading.textContent = mode === 'edit' ? 'Edit event' : (opts.prefill ? 'Duplicate event' : 'New event');

    let targetCalendarId = mode === 'edit' ? opts.event.extendedProps.calendarId
        : ((opts.prefill && opts.prefill.calendarId) || defaultCalendarId());
    let writable = mode === 'edit' ? isEntryWritable(opts.event) : isCalendarWritable(targetCalendarId);
    isReadOnlyForm = !writable;
    editableFields.forEach(el => el.disabled = !writable);
    saveButton.style.display = writable ? '' : 'none';
    saveButton.disabled = !writable;
    deleteButton.style.display = (writable && mode === 'edit') ? '' : 'none';
    deleteButton.disabled = !writable;
    cancelButton.textContent = writable ? 'Cancel' : 'Close';

    let start, end, allDay, recur;
    if (mode === 'edit') {
        let ev = opts.event;
        titleInput.value = ev.title;
        allDay = ev.allDay;
        let masterRecur = ev.extendedProps.recur || null;

        if (masterRecur && editScope === 'all') {
            let range = seriesFormRange(ev, masterRecur, allDay);
            start = range.start;
            end = range.end;
            recur = masterRecur;
        } else if (masterRecur && editScope === 'following') {
            start = ev.start;
            end = toFormEnd(ev.end || ev.start, allDay);
            recur = adjustRecurForFollowing(ev, masterRecur, allDay);
        } else {
            // editScope === 'this', or a plain non-recurring event
            start = ev.start;
            end = toFormEnd(ev.end || ev.start, allDay);
            recur = null;
        }

        locationInput.value = ev.extendedProps.location || '';
        statusInput.value = ev.extendedProps.status || 'active';
        descriptionInput.value = ev.extendedProps.description || '';
        showReminderIn(eventReminderSelect, ev.extendedProps.reminder);
        renderCalendarSelectOptions(ev.extendedProps.calendarId);
    } else {
        let prefill = opts.prefill || {};
        titleInput.value = prefill.title || '';
        allDay = opts.allDay || false;
        start = opts.date;
        // opts.endDate is exclusive, same as ev.end - needs the same
        // toFormEnd() conversion.
        end = toFormEnd(opts.endDate, allDay);
        locationInput.value = prefill.location || '';
        statusInput.value = prefill.status || 'active';
        descriptionInput.value = prefill.description || '';
        showReminderIn(eventReminderSelect, prefill.reminder == null ? null : prefill.reminder);
        recur = prefill.recur || null;
        prefillRecur = recur;
        renderCalendarSelectOptions(prefill.calendarId);
    }

    allDayInput.checked = allDay;
    setInputMode(allDay);
    startDateInput.value = toDateInputValue(start);
    startTimeInput.value = allDay ? '09:00' : toTimeInputValue(start);
    endDateInput.value = toDateInputValue(end);
    endTimeInput.value = allDay ? '10:00' : toTimeInputValue(end);
    // The length this event already has is the one to keep as the start moves.
    readFormSpan();
    populateRecurForm(recur);
    // editing a single split-off occurrence can't independently repeat
    repeatSection.style.display = (editScope === 'this') ? 'none' : '';

    armModalTapGuard();
    openDialog(modalBackdrop, titleInput);
    formOpenedWith = formState(modalBackdrop);
}

// What a form holds, as it was opened: leaving it by Cancel, Escape, Back or a tap beside it,
// with something changed, asks first, as the Address Book does. Save and Delete don't.
let formOpenedWith = null;

function formState(backdrop) {
    return JSON.stringify(Array.from(backdrop.querySelectorAll('input, select, textarea, .weekday-toggle'), function (el) {
        return el.matches('.weekday-toggle') ? el.classList.contains('selected') : el.matches('[type=checkbox], [type=radio]') ? el.checked : el.value;
    }));
}

function leaveForm(backdrop, close) {
    if (formState(backdrop) === formOpenedWith) close();
    else openConfirmModal('Discard your changes?', close, 'Discard');
}

function closeModal() {
    closeDialog(modalBackdrop);
    editingEvent = null;
    editScope = 'all';
    calendar.unselect();
}

function openScopeModal(ev, action) {
    pendingScopeEvent = ev;
    pendingScopeAction = action;
    let verb = action === 'delete' ? 'delete' : (action === 'move' ? 'move' : 'change');
    scopeSubtitle.textContent = 'Which events would you like to ' + verb + '?';
    document.querySelector('input[name="scope"][value="this"]').checked = true;
    openDialog(scopeModalBackdrop);
}

function closeScopeModal() {
    pendingScopeEvent = null;
    pendingMove = null;
    closeDialog(scopeModalBackdrop);
}

allDayInput.addEventListener('change', function () {
    setInputMode(allDayInput.checked);
    // Switching mode changes which halves of the span are meaningful, so the
    // length is re-read from what is on screen rather than carried over.
    readFormSpan();
});

startTimeInput.addEventListener('change', applyFormSpan);
endDateInput.addEventListener('change', readFormSpan);
endTimeInput.addEventListener('change', readFormSpan);

repeatFreqInput.addEventListener('change', function () {
    // A shortcut, not a frequency of its own: it resolves at once into the
    // weekly rule it stands for, with the five days ticked where they can be
    // seen and changed, so nothing past this point knows it was ever offered.
    if (repeatFreqInput.value === 'weekday') {
        repeatFreqInput.value = 'weekly';
        setSelectedWeekdays(['MO', 'TU', 'WE', 'TH', 'FR']);
    }
    updateRepeatVisibility();
});
repeatMonthlyModeInput.addEventListener('change', updateRepeatVisibility);
repeatEndInput.addEventListener('change', updateRepeatVisibility);

weekdayToggleButtons.forEach(function (btn) {
    btn.addEventListener('click', function () {
        btn.classList.toggle('selected');
    });
});

// The end keeps the entry's length when its start date changes.
startDateInput.addEventListener('change', function () {
    applyFormSpan();
});

cancelButton.addEventListener('click', function () { leaveForm(modalBackdrop, closeModal); });

modalBackdrop.addEventListener('click', function (e) {
    if (e.target === modalBackdrop) leaveForm(modalBackdrop, closeModal);
});

scopeConfirmButton.addEventListener('click', function () {
    let ev = pendingScopeEvent;
    let action = pendingScopeAction;
    let moved = pendingMove;
    let chosen = document.querySelector('input[name="scope"]:checked');
    let scope = chosen ? chosen.value : 'this';
    closeScopeModal();
    if (action === 'delete') {
        performScopedDelete(ev, scope);
    } else if (action === 'move') {
        if (moved) moveOccurrence(ev, scope, moved);
    } else {
        openModal('edit', { event: ev, scope: scope });
    }
});
scopeCancelButton.addEventListener('click', closeScopeModal);
scopeModalBackdrop.addEventListener('click', function (e) {
    if (e.target === scopeModalBackdrop) closeScopeModal();
});

popoverCloseButton.addEventListener('click', hideEventPopover);

// Shared by the popover's Edit button and double-clicking an event
// directly - both should go through the same recurring-scope prompt.
function openEditFor(ev) {
    if (isEntryWritable(ev) && ev.extendedProps.recur) {
        openScopeModal(ev, 'edit');
    } else {
        openModal('edit', { event: ev, scope: 'all' });
    }
}

popoverEditButton.addEventListener('click', function () {
    let ev = popoverEvent;
    hideEventPopover();
    openEditFor(ev);
});

popoverDeleteButton.addEventListener('click', function () {
    let ev = popoverEvent;
    // Defensive backstop - button is already absent when not writable.
    if (!isCalendarWritable(ev.extendedProps.calendarId)) return;
    hideEventPopover();
    if (ev.extendedProps.recur) {
        openScopeModal(ev, 'delete');
    } else {
        confirmDeleteEvent(ev, function () { removeAndPersist(ev); });
    }
});

// A new event with what the clicked one has, from its date: a repeating event's rule goes
// with it whole, text the dialog can't show included, as its reminder does, and the copy
// runs from here on by the same rule. The series' own excluded and added dates are its
// history, not the copy's, and an added date is one occurrence, so its copy is one event.
popoverDuplicateButton.addEventListener('click', function () {
    let ev = popoverEvent;
    let recur = ev.extendedProps.recur;
    let added = recur && (recur.rdates || []).indexOf(toLocalInputValue(ev.start, ev.allDay)) >= 0;
    hideEventPopover();
    openModal('create', {
        date: ev.start,
        endDate: ev.end || ev.start,
        allDay: ev.allDay,
        prefill: {
            title: ev.title,
            location: ev.extendedProps.location,
            status: ev.extendedProps.status,
            description: ev.extendedProps.description,
            reminder: ev.extendedProps.reminder,
            recur: recur && recur.freq && !added ? Object.assign({}, recur, { dtstart: null, exdates: [], rdates: [] }) : null,
            calendarId: ev.extendedProps.calendarId
        }
    });
});

// Export and email both cross to the host: it owns the stored file, the
// Android download bridge and the Peergos Email app. Share crosses for the
// same reason - Peergos' share primitives live there.
popoverExportButton.addEventListener('click', function () {
    exportEventAsIcs(popoverEvent);
    hideEventPopover();
});

popoverEmailButton.addEventListener('click', function () {
    emailEvent(popoverEvent);
    hideEventPopover();
});

popoverShareButton.addEventListener('click', function () {
    let ev = popoverEvent;
    hideEventPopover();
    requestShare(Object.assign({ target: 'event' }, hostEventRef(ev)), ev.title);
});

// Defaults to real "now", not whatever date happens to be in view -
// matches other calendar apps' always-visible create button.
// The one "new" control in the app has to offer both kinds of thing now -
// creating a task from the sidebar only is a dead end for anyone who
// reaches for the + first.
toolbarAddButton.addEventListener('click', function () {
    let wasOpen = addMenu.classList.contains('open');
    closeAllCalendarMenus();
    if (wasOpen) return;
    addMenu.classList.add('open');
    toolbarAddButton.setAttribute('aria-expanded', 'true');
});

addMenuEventButton.addEventListener('click', function () {
    closeAllCalendarMenus();
    let now = new Date();
    openModal('create', { date: now, endDate: new Date(now.getTime() + 3600000), allDay: false });
});

addMenuTaskButton.addEventListener('click', function () {
    closeAllCalendarMenus();
    openTaskModal('create', null);
});

// Month <select> (hardcoded English names) + a plain year number input,
// not a year <select> (would need an arbitrary min/max cap) or a native
// date input (renders/positions inconsistently across browsers).
let MONTH_NAMES = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
MONTH_NAMES.forEach(function (name, i) {
    let option = document.createElement('option');
    option.value = i;
    option.textContent = name;
    gotoDateMonthInput.appendChild(option);
});

// A dialog like the rest, centred on the same backdrop, rather than a box
// hung under the title: it holds two fields and is dismissed the way the
// other dialogs are. The grid moves behind it as the fields change.
function openGotoDatePicker(anchorEl) {
    let current = calendar.getDate();
    gotoDateMonthInput.value = current.getMonth();
    gotoDateYearInput.value = current.getFullYear();
    anchorEl.setAttribute('aria-expanded', 'true');
    openDialog(gotoDateBackdrop, gotoDateMonthInput);
}

function closeGotoDatePicker() {
    closeDialog(gotoDateBackdrop);
    let trigger = calendarEl.querySelector('.goto-date-trigger');
    if (trigger) trigger.setAttribute('aria-expanded', 'false');
    phoneTitle.setAttribute('aria-expanded', 'false');
}

gotoDateBackdrop.addEventListener('click', function (e) {
    if (e.target === gotoDateBackdrop) closeGotoDatePicker();
});

// Preserves the currently-viewed day-of-month where possible, clamped to
// however many days the target month actually has (Jan 31 -> Feb 28/29,
// not an overflow into March).
function navigateToSelectedMonthYear() {
    let year = parseInt(gotoDateYearInput.value, 10);
    if (!year) return; // empty/cleared year field - not a real value yet
    let month = parseInt(gotoDateMonthInput.value, 10);
    let day = Math.min(calendar.getDate().getDate(), new Date(year, month + 1, 0).getDate());
    gotoDateWithTransition(new Date(year, month, day));
}

gotoDateMonthInput.addEventListener('change', navigateToSelectedMonthYear);
gotoDateYearInput.addEventListener('change', navigateToSelectedMonthYear);

// 'change' alone (fires on blur) isn't enough on mobile - a numeric
// keyboard often has no Enter/Done key to trigger it. Debounced 'input'
// navigates automatically instead, but only once 4 digits are in -
// otherwise "1" or "20" would jump to year 1 or 20 mid-type.
let gotoDateYearInputTimer = null;
gotoDateYearInput.addEventListener('input', function () {
    clearTimeout(gotoDateYearInputTimer);
    if (gotoDateYearInput.value.length !== 4) return;
    gotoDateYearInputTimer = setTimeout(navigateToSelectedMonthYear, 600);
});

function stepGotoDateYear(delta) {
    let year = (parseInt(gotoDateYearInput.value, 10) || calendar.getDate().getFullYear()) + delta;
    gotoDateYearInput.value = Math.max(1, Math.min(9999, year));
    navigateToSelectedMonthYear();
}

// Explicit +/- buttons instead of relying on the year field's own
// native spinner arrows - those are notoriously tiny/unreliable to tap
// on a touch screen.
gotoDateYearDownButton.addEventListener('click', function () { stepGotoDateYear(-1); });
gotoDateYearUpButton.addEventListener('click', function () { stepGotoDateYear(1); });

overflowMenuButton.addEventListener('click', function () {
    let wasOpen = overflowMenu.classList.contains('open');
    closeAllCalendarMenus();
    if (wasOpen) return;
    overflowMenu.classList.add('open');
    overflowMenuButton.setAttribute('aria-expanded', 'true');
});

overflowRefreshButton.addEventListener('click', function () {
    closeAllCalendarMenus();
    requestRefresh();
});

overflowImportButton.addEventListener('click', function () {
    closeAllCalendarMenus();
    icsFileInput.click();
});


function formatImportSummary(imported, importedTasks, duplicates, failed, simplified, leftOut) {
    if (imported === 0 && importedTasks === 0 && duplicates === 0 && failed === 0 && !leftOut)
        return 'No events or tasks found in this file.';
    let parts = [];
    if (imported > 0 || importedTasks === 0)
        parts.push(imported === 1 ? 'Imported 1 event.' : 'Imported ' + imported + ' events.');
    if (importedTasks > 0)
        parts.push(importedTasks === 1 ? 'Imported 1 task.' : 'Imported ' + importedTasks + ' tasks.');
    if (duplicates > 0) parts.push(duplicates === 1 ? '1 already existed and was skipped.' : duplicates + ' already existed and were skipped.');
    if (failed > 0) parts.push(failed === 1 ? '1 could not be read and was skipped.' : failed + ' could not be read and were skipped.');
    // Recurrence with BY* parts this app's UI can't represent (see
    // parseIcsRRuleValue) still imports, but on a plain repeat - worth
    // saying so, since the occurrence dates can then differ from the
    // source file.
    if (simplified > 0) parts.push(simplified === 1 ? '1 event had its recurrence simplified - some repeat options aren\'t supported.' : simplified + ' events had their recurrence simplified - some repeat options aren\'t supported.');
    if (leftOut) parts.push(leftOut);
    return parts.join(' ');
}

const NOT_AN_ICS_FILE = "This doesn't look like a valid .ics calendar file.";

function countOf(n, noun) {
    return n + ' ' + noun + (n === 1 ? '' : 's');
}

// What one file holds, parsed once: counted for the question, then imported from as the
// answer says. Null for a file that is not a calendar at all - otherwise a wrong-file-type
// pick reads as a misleading "0 events".
function readIcsText(text) {
    if (!text || text.indexOf('BEGIN:VCALENDAR') === -1) return null;
    return parseIcsFile(text);
}

// The parser files every entry under the default calendar; an imported one lands in the
// calendar it was imported into, and takes that calendar's colour.
function placeParsedIn(data, calendarId) {
    data.extendedProps.calendarId = calendarId;
    data.color = colorForCalendarId(calendarId);
}

// Writes as much of one parsed file as `choice` asks for: which kinds ({events, tasks}) and
// which calendar (calendarId). Comes back with the counts the summary reports.
function importParsed(parsed, choice) {
    let result = { imported: 0, importedTasks: 0, duplicates: 0, simplified: 0, failed: parsed.failed, added: [], saveRequest: null };
    // what the host found stored in the chosen calendar, months the grid has not loaded included
    let stored = choice.existing || new Set();
    // Collected and written in one message rather than one per item: a file
    // with hundreds of events would otherwise be hundreds of round trips to
    // the host, each its own write, with nothing on screen but a spinner.
    let batch = [];
    if (choice.events) parsed.events.forEach(function (data) {
        let wasSimplified = !!data.__recurSimplified;
        delete data.__recurSimplified;
        if (calendar.getEventById(data.id) || stored.has(data.id)) {
            result.duplicates++;
            return;
        }
        // An entry imported from a file - one exported from a snapshot, say - is the user's
        // own from here on, and carries none of the bookkeeping that made it a snapshot.
        if (data.extendedProps && data.extendedProps.sourceLines) {
            data.extendedProps.sourceLines = withoutSharedPointer(data.extendedProps.sourceLines);
        }
        placeParsedIn(data, choice.calendarId);
        let ev = calendar.addEvent(data);
        if (!ev) return;
        let placement = placementOf(ev);
        eventPlacements[ev.id] = placement;
        batch.push(eventSavePayload(ev, placement));
        result.added.push(ev.id);
        result.imported++;
        if (wasSimplified) result.simplified++;
    });
    if (choice.tasks) parsed.tasks.forEach(function (task) {
        if (getTaskById(task.id) || stored.has(task.id)) {
            result.duplicates++;
            return;
        }
        if (!choice.calendarId) return;
        task.calendarId = choice.calendarId;
        tasks.push(task);
        taskCalendars[task.id] = choice.calendarId;
        batch.push(taskSavePayload(task));
        syncTaskEvent(task);
        result.importedTasks++;
    });
    if (result.importedTasks > 0) renderTaskList();
    // Under an id the host answers with `savedAll` once the save is over, written, cancelled
    // from its progress bar or failed - importFiles waits for that before it says what happened.
    if (batch.length > 0 && !isGuestSession) {
        result.saveRequest = ++importSaveSeq;
        hostSend({ type: 'saveAll', items: batch, requestId: result.saveRequest });
    }
    if (result.imported > 0 || result.importedTasks > 0) applyCalendarVisibility();
    return result;
}

// Everything in one file, into the default calendar, without asking. That is what a guest
// opening a link to an .ics gets - shown on the grid, never written - and what a caller that
// has already decided gets. Someone importing into their own calendars is asked first: see
// importFiles.
function importIcsText(text) {
    let parsed = readIcsText(text);
    if (!parsed) {
        openImportSummaryModal(NOT_AN_ICS_FILE);
        return [];
    }
    let result = importParsed(parsed, { calendarId: defaultCalendarId(), events: true, tasks: true });
    // A guest is reading a link, not importing: nothing was written, and there is no
    // account here for it to have been written to. The entries are simply on the grid,
    // so a summary counting what was "imported" would be telling them about a thing
    // that did not happen.
    if (!isGuestSession)
        openImportSummaryModal(formatImportSummary(result.imported, result.importedTasks, result.duplicates, result.failed, result.simplified));
    return result.added;
}

function leftOutOf(parsed, choice) {
    let out = [];
    if (!choice.events && parsed.events.length > 0) out.push(countOf(parsed.events.length, 'event'));
    if (!choice.tasks && parsed.tasks.length > 0) out.push(countOf(parsed.tasks.length, 'task'));
    return out.length === 0 ? '' : 'Left out: ' + out.join(' and ') + '.';
}

// When each kind in a file falls, for the question: the span of its dates, how many events
// repeat, and how many tasks have no date at all - a count kept on one line with its word.
let IMPORT_DATE_FORMAT = new Intl.DateTimeFormat(APP_LOCALE, { month: 'short', day: 'numeric', year: 'numeric' });

function importDateSpan(dates) {
    if (dates.length === 0) return '';
    let first = dates.reduce(function (a, b) { return a < b ? a : b; });
    let last = dates.reduce(function (a, b) { return a > b ? a : b; });
    return IMPORT_DATE_FORMAT.formatRange(first, last);
}

// A series starts on its own first occurrence; anything else on its start.
function parsedEventStart(data) {
    let recur = data.extendedProps && data.extendedProps.recur;
    if (recur && recur.dtstart) return new Date(recur.dtstart.indexOf('T') === -1 ? recur.dtstart + 'T00:00' : recur.dtstart);
    return data.start instanceof Date ? data.start : new Date(data.start);
}

function importDatesOf(parsed) {
    let starts = parsed.events.map(parsedEventStart).filter(function (d) { return !isNaN(d); });
    let repeating = parsed.events.filter(function (e) { return e.extendedProps && e.extendedProps.recur; }).length;
    let events = [importDateSpan(starts)];
    if (repeating > 0) events.push(repeating + '\u00a0repeating');
    let dues = parsed.tasks.map(function (t) { return t.due; })
        .filter(function (d) { return d instanceof Date && !isNaN(d); });
    let undated = parsed.tasks.length - dues.length;
    let tasks = [];
    if (dues.length > 0) tasks.push('due\u00a0' + importDateSpan(dues));
    if (undated > 0) tasks.push(undated === parsed.tasks.length ? (undated === 1 ? 'no due date' : 'no due dates') : undated + '\u00a0undated');
    return { events: events.filter(Boolean).join(' · '), tasks: tasks.join(' · ') };
}

// What happened to one file, once its save is over.
function describeImport(r, parsed, choice, saved) {
    if (saved.outcome === 'cancelled') return 'Cancelled while saving: what was saved before then stays.';
    if (saved.outcome === 'failed') return 'Could not be saved.';
    let summary = formatImportSummary(r.imported, r.importedTasks, r.duplicates, r.failed, r.simplified, leftOutOf(parsed, choice));
    // only when the store changed between the question's check and the save
    if (saved.kept > 0)
        summary += ' ' + (saved.kept === 1 ? '1 was already stored and was left as it was.' : saved.kept + ' were already stored and were left as they were.');
    return summary;
}

let importSaveSeq = 0;
let pendingImportSaves = Object.create(null);

function awaitImportSave(requestId, done) {
    if (requestId == null) {
        done({ outcome: 'done', kept: 0 });
        return;
    }
    pendingImportSaves[requestId] = done;
}

function handleSavedAll(data) {
    let done = pendingImportSaves[data.requestId];
    if (!done) return;
    delete pendingImportSaves[data.requestId];
    done({
        outcome: data.outcome === 'cancelled' || data.outcome === 'failed' ? data.outcome : 'done',
        kept: Number(data.kept) || 0
    });
}

// One import at a time, however its files arrive: several picked at once, more picked while
// those are still being asked about or saved, an .ics opened from the drive - they join the
// queue and are asked about in turn. Each file is a question of its own: how many events and
// how many tasks it holds and when, how many of them are already here, which kinds to bring in,
// and into which calendar - one there is, or a new one - with the previous file's calendar where
// the next question starts. Leaving a question any way but Import leaves that file out. Nothing
// of a file is written before its question is answered, and the next question waits until the
// host says that file's save is over - so two saves never run at once, and the one summary at
// the end says what actually happened. There is none when every file was left out on purpose.
// `files` are {name, read}, read giving a promise of the file's text.
let importQueue = null;

function importFiles(files) {
    if (files.length === 0) return;
    if (importQueue) {
        Array.prototype.push.apply(importQueue.files, files);
        return;
    }
    if (defaultCalendarId() == null) {
        openImportSummaryModal("There's no calendar here to import into.");
        return;
    }
    let queue = importQueue = { files: files.slice(), said: [], worthTelling: false, lastCalendarId: null };
    let say = function (file, text, worthTelling) {
        queue.said.push({ name: file.name, text: text });
        if (worthTelling !== false) queue.worthTelling = true;
    };
    let step = function (index) {
        if (index >= queue.files.length) {
            importQueue = null;
            if (!queue.worthTelling) return;
            let several = queue.files.length > 1;
            openImportSummaryModal(queue.said.map(function (line) {
                return several ? line.name + ': ' + line.text : line.text;
            }).join('\n'));
            return;
        }
        let file = queue.files[index];
        let next = function () { step(index + 1); };
        file.read().then(function (text) {
            let parsed = readIcsText(text);
            if (!parsed) {
                say(file, NOT_AN_ICS_FILE);
                next();
                return;
            }
            if (parsed.events.length === 0 && parsed.tasks.length === 0) {
                say(file, formatImportSummary(0, 0, 0, parsed.failed, 0));
                next();
                return;
            }
            askWhatToImport(file.name, index, queue.files.length, parsed, queue.lastCalendarId, function (choice) {
                if (choice == null) {
                    say(file, 'Not imported.', false);
                    next();
                    return;
                }
                queue.lastCalendarId = choice.calendarId;
                let r = importParsed(parsed, choice);
                awaitImportSave(r.saveRequest, function (saved) {
                    say(file, describeImport(r, parsed, choice, saved));
                    next();
                });
            });
        }, function () {
            say(file, 'Could not read that file.');
            next();
        });
    };
    step(0);
}

// --- The import question ---

// No calendar name can hold a '+', so this can never be one.
const NEW_CALENDAR_CHOICE = '+new';

let importAnswer = null;
let importAbout = null;
let importCheck = { requestId: 0, ids: null };
let importCheckSeq = 0;
let importCreating = false;

// A kind the file has none of stays in view, unticked and greyed, so the question reads the
// same whatever the file holds.
function offerImportKind(input, label, datesEl, count, noun, dates) {
    input.checked = count > 0;
    input.disabled = count === 0;
    label.textContent = countOf(count, noun);
    datesEl.textContent = dates ? ' · ' + dates : '';
}

function choosingNewCalendar() {
    return importCalendarSelect.value === NEW_CALENDAR_CHOICE;
}

// The rules the host holds a calendar name to, asked here first so the question can say what
// is wrong before anything is sent: any language, at most 64 characters, and nothing that does
// not show as itself - control characters, zero-width ones with no place in a name, and those
// that change the order text shows in. Invisible characters at either end are dropped.
const CALENDAR_NAME_REFUSED = /[\p{Cc}\p{Zl}\p{Zp}\u200B\u2060-\u2064\uFEFF\u202A-\u202E\u2066-\u2069]/u;

function calendarNameOf(text) {
    return text.normalize('NFC').replace(/^[\s\p{Cf}]+|[\s\p{Cf}]+$/gu, '');
}

function newCalendarNameProblem(name) {
    let trimmed = calendarNameOf(name);
    if (!/[^\s\p{Cf}]/u.test(trimmed)) return 'Give the new calendar a name.';
    if (trimmed === '.' || trimmed === '..' || trimmed.length > 64 || CALENDAR_NAME_REFUSED.test(trimmed))
        return "A calendar name can't have line breaks, control or invisible characters.";
    if (calendars.some(function (c) { return c.name === trimmed || c.id === trimmed; }))
        return 'There is already a calendar called ' + trimmed + '.';
    return null;
}

// A calendar made for a file is named after it: its name without the extension, without what
// a calendar name can't have, and numbered on when that name is taken. Cut by character, not by
// UTF-16 unit, so an emoji is never halved.
function suggestedCalendarName(fileName) {
    let base = Array.from(calendarNameOf(fileName.replace(/\.[^.]*$/, '')).replace(new RegExp(CALENDAR_NAME_REFUSED.source, 'gu'), ' ')
        .replace(/\s+/g, ' ').trim()).slice(0, 40).join('').trim();
    if (base === '') base = 'Imported';
    let name = base;
    for (let n = 2; newCalendarNameProblem(name) != null; n++) name = base + ' ' + n;
    return name;
}

function updateImportConfirm() {
    let problem = choosingNewCalendar() ? newCalendarNameProblem(importNewName.value) : null;
    importNewError.textContent = problem || '';
    importNewError.hidden = !problem;
    importConfirmButton.disabled = importCreating || !importCalendarSelect.value || !!problem
        || !(importEventsInput.checked || importTasksInput.checked);
}

// Which of the ticked entries are already here: those this page holds, in any calendar, and
// those the host finds stored in the chosen calendar - months the grid has not loaded
// included. A new calendar holds nothing yet. Asked again whenever the calendar changes, and
// an answer to an earlier asking is dropped.
function checkImportDuplicates() {
    let target = importCalendarSelect.value;
    importCheck = { requestId: ++importCheckSeq, ids: null };
    if (!target || target === NEW_CALENDAR_CHOICE) importCheck.ids = new Set();
    else hostSend({ type: 'listCalendarIds', requestId: importCheck.requestId, calendarName: target });
    renderImportDuplicates();
}

function handleCalendarIds(data) {
    if (data.requestId !== importCheck.requestId) return;
    importCheck.ids = new Set(Array.isArray(data.ids) ? data.ids.map(String) : []);
    renderImportDuplicates();
}

function renderImportDuplicates() {
    if (importCheck.ids == null) {
        importDuplicatesLine.hidden = false;
        importDuplicatesLine.textContent = 'Checking which of these are already here…';
        return;
    }
    let stored = importCheck.ids, n = 0;
    if (importAbout && importEventsInput.checked)
        importAbout.events.forEach(function (e) { if (calendar.getEventById(e.id) || stored.has(e.id)) n++; });
    if (importAbout && importTasksInput.checked)
        importAbout.tasks.forEach(function (t) { if (getTaskById(t.id) || stored.has(t.id)) n++; });
    importDuplicatesLine.hidden = n === 0;
    importDuplicatesLine.textContent = n === 1
        ? '1 of these is already in your calendars and will be skipped.'
        : n + ' of these are already in your calendars and will be skipped.';
}

function askWhatToImport(name, index, total, parsed, preferredCalendarId, answer) {
    importAnswer = answer;
    importAbout = parsed;
    importAbout.fileName = name;
    importCreating = false;
    importFileLine.textContent = total > 1 ? name + ' (' + (index + 1) + ' of ' + total + ')' : name;
    let dates = importDatesOf(parsed);
    offerImportKind(importEventsInput, importEventsLabel, importEventsDates, parsed.events.length, 'event', dates.events);
    offerImportKind(importTasksInput, importTasksLabel, importTasksDates, parsed.tasks.length, 'task', dates.tasks);
    // Calendars that can be written to - a read-only one is not offered, and the previous
    // file's choice only carries over while it still is one - and a new one, last.
    let preferred = preferredCalendarId && getCalendarById(preferredCalendarId)
        && !getCalendarById(preferredCalendarId).readOnly ? preferredCalendarId : null;
    renderCalendarSelectOptions(preferred, importCalendarSelect);
    let newOption = document.createElement('option');
    newOption.value = NEW_CALENDAR_CHOICE;
    newOption.textContent = 'New calendar…';
    importCalendarSelect.appendChild(newOption);
    importNewName.value = '';
    importNewCalendar.hidden = true;
    importNote.hidden = parsed.failed === 0;
    importNote.textContent = parsed.failed === 1
        ? "1 entry in this file can't be read and will be skipped."
        : parsed.failed + " entries in this file can't be read and will be skipped.";
    importCancelButton.textContent = index + 1 < total ? 'Skip' : 'Cancel';
    importConfirmButton.textContent = 'Import';
    checkImportDuplicates();
    updateImportConfirm();
    openDialog(importModalBackdrop, [importEventsInput, importTasksInput].find(function (box) { return !box.disabled; }));
}

function answerImport(choice) {
    let answer = importAnswer;
    importAnswer = null;
    importAbout = null;
    importCreating = false;
    closeDialog(importModalBackdrop);
    if (answer) answer(choice);
}

// Every way out of the question but Import - Cancel or Skip, Escape, the close button, a tap
// beside it, Android's back - leaves this file out.
function closeImportModal() {
    answerImport(null);
}

let calendarAddSeq = 0;
let pendingCalendarAdds = Object.create(null);

// The host makes the calendar under its own checks and answers either way: `respondAddCalendar`
// with the name it made, or with `failed`.
function createCalendarForImport(name, done) {
    let requestId = ++calendarAddSeq;
    pendingCalendarAdds[requestId] = done;
    hostSend({ type: 'requestAddCalendar', newName: name, newColor: randomCalendarColor(), requestId: requestId });
}

function handleCalendarAdded(data) {
    if (!data.failed) respondToCalendarAdd(data.newName, data.newColor);
    let done = data.requestId != null ? pendingCalendarAdds[data.requestId] : null;
    if (!done) return;
    delete pendingCalendarAdds[data.requestId];
    done(!data.failed && !!data.newName, data.newName);
}

function onImportKindsChange() {
    renderImportDuplicates();
    updateImportConfirm();
}

importEventsInput.addEventListener('change', onImportKindsChange);
importTasksInput.addEventListener('change', onImportKindsChange);
importCalendarSelect.addEventListener('change', function () {
    let isNew = choosingNewCalendar();
    importNewCalendar.hidden = !isNew;
    if (isNew && importNewName.value === '' && importAbout) importNewName.value = suggestedCalendarName(importAbout.fileName);
    checkImportDuplicates();
    updateImportConfirm();
});
importNewName.addEventListener('input', updateImportConfirm);
importCancelButton.addEventListener('click', closeImportModal);

importForm.addEventListener('submit', function (e) {
    e.preventDefault();
    if (importConfirmButton.disabled) return;
    let choice = {
        events: importEventsInput.checked,
        tasks: importTasksInput.checked,
        existing: importCheck.ids || new Set()
    };
    if (!choosingNewCalendar()) {
        choice.calendarId = importCalendarSelect.value;
        answerImport(choice);
        return;
    }
    // Made first, then filled. The question stays up meanwhile, and an answer that comes back
    // after it was left - or after it moved on to another file - is not taken for that one's.
    let asked = importAnswer;
    importCreating = true;
    importConfirmButton.textContent = 'Creating…';
    updateImportConfirm();
    createCalendarForImport(calendarNameOf(importNewName.value), function (ok, name) {
        if (importAnswer !== asked) return;
        importCreating = false;
        importConfirmButton.textContent = 'Import';
        if (!ok) {
            updateImportConfirm();
            importNewError.textContent = "Couldn't make that calendar.";
            importNewError.hidden = false;
            return;
        }
        choice.calendarId = name;
        choice.existing = new Set();
        answerImport(choice);
    });
});

importModalBackdrop.addEventListener('click', function (e) {
    if (e.target === importModalBackdrop) closeImportModal();
});

function readFileText(file) {
    return new Promise(function (resolve, reject) {
        let reader = new FileReader();
        reader.onload = function () { resolve(reader.result); };
        reader.onerror = function () { reject(reader.error); };
        reader.readAsText(file);
    });
}

icsFileInput.addEventListener('change', function () {
    let picked = Array.from(icsFileInput.files || []);
    // Emptied straight away, so picking the same files again is still a change.
    icsFileInput.value = '';
    importFiles(picked.map(function (file) {
        return { name: file.name, read: function () { return readFileText(file); } };
    }));
});

// Not a click-to-open trigger (a phone's is #search-open-button): clicking
// the search button just focuses the input - results already render live.
searchButton.addEventListener('click', function () {
    searchInput.focus();
});

searchInput.addEventListener('input', function () {
    searchClearButton.classList.toggle('visible', searchInput.value.length > 0);
    ensureSearchIndex();
    renderSearchResults(searchInput.value);
});

// Re-opens the dropdown when refocusing an already-typed query. Also where
// the sweep starts: searching is the first moment the months outside the
// grid are worth the reads, and most sessions never search at all.
searchInput.addEventListener('focus', function () {
    ensureSearchIndex();
    if (searchInput.value.trim()) renderSearchResults(searchInput.value);
});

searchClearButton.addEventListener('click', function () {
    clearSearch();
    searchInput.focus();
});

// Below MOBILE_BREAKPOINT (matches calendar.css's `@media (max-width:
// 700px)`), sidebar is an off-canvas drawer; above it, a collapsing column.
let MOBILE_BREAKPOINT = 700;
// Firefox holds a frame's new size back until the frame is painted or its layout is read:
// without this, PHONE_QUERY answers for the old size here and for the new one further down.
document.body.getBoundingClientRect();
let PHONE_QUERY = window.matchMedia('(max-width: ' + MOBILE_BREAKPOINT + 'px)');
// Chromium drops a list's change event if its matches is read between a resize
// and the next frame, so reads outside the listeners below go to a second list.
let PHONE_NOW = window.matchMedia(PHONE_QUERY.media);

// The calendar list is open beside the grid wherever both fit - a month still
// has 130px a day at 1200px with it open - and starts closed below that. Open at
// once rather than by the toggle's slide, which narrows the grid after Year has
// scrolled to this month and leaves it some months off.
if (window.innerWidth >= 1200) {
    sidebar.style.transition = 'none';
    sidebar.classList.remove('collapsed');
    sidebar.getBoundingClientRect();
    sidebar.style.transition = '';
}

sidebarToggleButton.addEventListener('click', function () {
    if (window.innerWidth <= MOBILE_BREAKPOINT) {
        sidebar.classList.toggle('open');
        sidebarBackdrop.classList.toggle('open');
    } else {
        sidebar.classList.toggle('collapsed');
    }
});

sidebarBackdrop.addEventListener('click', closeSidebar);

addCalendarButton.addEventListener('click', function () {
    openCalendarModal('create', null);
});

calendarForm.addEventListener('submit', function (e) {
    e.preventDefault();
    let name = calendarNameInput.value.trim();
    if (!name) return;
    let color = selectedCalendarColor();
    if (editingCalendarId) {
        let cal = getCalendarById(editingCalendarId);
        if (cal && cal.color !== color) requestCalendarColorChange(cal, color);
        if (cal && cal.name !== name) requestRenameCalendar(cal, name);
    } else {
        requestAddCalendar(name, color);
    }
    closeCalendarModal();
});

calendarDeleteButton.addEventListener('click', function () {
    if (!editingCalendarId) return;
    let id = editingCalendarId;
    closeCalendarModal();
    deleteCalendar(id);
});

calendarEmptyButton.addEventListener('click', function () {
    if (!editingCalendarId) return;
    let id = editingCalendarId;
    closeCalendarModal();
    emptyCalendar(id);
});

calendarCancelButton.addEventListener('click', closeCalendarModal);

calendarModalBackdrop.addEventListener('click', function (e) {
    if (e.target === calendarModalBackdrop) closeCalendarModal();
});

confirmOkButton.addEventListener('click', function () {
    let action = pendingConfirmAction;
    closeConfirmModal();
    if (action) action();
});

confirmCancelButton.addEventListener('click', closeConfirmModal);

confirmModalBackdrop.addEventListener('click', function (e) {
    if (e.target === confirmModalBackdrop) closeConfirmModal();
});

importSummaryOkButton.addEventListener('click', closeImportSummaryModal);

importSummaryModalBackdrop.addEventListener('click', function (e) {
    if (e.target === importSummaryModalBackdrop) closeImportSummaryModal();
});

// Closes an open calendar "..." menu on any click outside it. Capture
// phase, not bubble: eventClick's stopPropagation() would otherwise hide
// clicks on events from a bubble-phase listener here.
let MENU_INTERNAL_SELECTOR = '.calendar-menu button, .calendar-menu-button, #overflow-menu-button, #toolbar-add-button, #view-menu-button';
document.addEventListener('click', function (e) {
    if (!e.target.closest(MENU_INTERNAL_SELECTOR)) closeAllCalendarMenus();
}, true);

// Closes the search results dropdown on any click outside #search-bar.
// Capture phase, same stopPropagation() reasoning as above.
document.addEventListener('click', function (e) {
    if (!searchBar.contains(e.target)) closeSearchResults();
}, true);

// Clicking outside the popover closes it without swallowing the click -
// whatever's underneath (another event, a day cell, a toolbar button)
// still fires in the same click, same as menus/search/the date picker.
document.addEventListener('click', function (e) {
    if (popover.classList.contains('open') && !popover.contains(e.target)) {
        hideEventPopover();
    }
}, true);

// A click on the page around this app - the host's own chrome - never reaches
// this document, so menus, search results and the popover would sit open
// behind it. Losing the window is that click, as far as they are concerned.
// Dialogs are left alone: they hold work in progress. So are the details whose
// link the host is asking about: its question is what took the window.
window.addEventListener('blur', function () {
    closeAllCalendarMenus();
    closeSearchResults();
    if (popover.classList.contains('open') && Date.now() - linkAskedAt > 1000) hideEventPopover();
});

// The mobile drawer is two elements moving together (#sidebar itself
// slides in via its own .open, #sidebar-backdrop dims behind it) -
// closing only one leaves the drawer visually stuck open.
function closeSidebar() {
    sidebar.classList.remove('open');
    sidebarBackdrop.classList.remove('open');
}

// Shared by Escape and the Android back button below - closes whichever
// overlay is currently on top, most-specific first.
function closeTopmostOverlay() {
    if (colorModalBackdrop.classList.contains('open')) closeColorPicker();
    else if (confirmModalBackdrop.classList.contains('open')) closeConfirmModal();
    else if (importModalBackdrop.classList.contains('open')) closeImportModal();
    else if (importSummaryModalBackdrop.classList.contains('open')) closeImportSummaryModal();
    else if (modalBackdrop.classList.contains('open')) leaveForm(modalBackdrop, closeModal);
    else if (taskModalBackdrop.classList.contains('open')) leaveForm(taskModalBackdrop, closeTaskModal);
    else if (emailChoiceBackdrop.classList.contains('open')) closeEmailChoice();
    else if (scopeModalBackdrop.classList.contains('open')) closeScopeModal();
    else if (gotoDateBackdrop.classList.contains('open')) closeGotoDatePicker();
    else if (calendarModalBackdrop.classList.contains('open')) closeCalendarModal();
    // Details opened from the "+N" list go with it, as Escape already takes both.
    else if (popover.classList.contains('open')) { hideEventPopover(); closeMoreList(); }
    else if (document.querySelector('.pg-more-list:not([hidden])')) closeMoreList();
    // The results and the phone's unfolded search go in one press. A second
    // would need the entry popstate arms below for what is still open, and
    // Android skips an entry pushed with no tap behind it.
    else if (searchResults.classList.contains('open')) { closeSearchResults(); foldSearch(); }
    else if (document.querySelector('.calendar-menu.open')) closeAllCalendarMenus();
    else if (utilityBar.classList.contains('searching')) foldSearch();
    else if (sidebarBackdrop.classList.contains('open')) closeSidebar();
}

document.addEventListener('keydown', function (e) {
    if (e.key === 'Escape') closeTopmostOverlay();
});

// Each dialog's close control. They dismiss the same thing Escape does -
// a dialog only shows its own control while it is the one on top.
document.querySelectorAll('[data-close-dialog]').forEach(function (button) {
    button.addEventListener('click', closeTopmostOverlay);
});

// The Android host app's MainActivity handles the hardware/gesture back
// button as webView.canGoBack() ? webView.goBack() : super.onBackPressed()
// - goBack() unwinds same-document history.pushState() entries as a
// popstate here without leaving the page, only falling through to
// actually exiting once there are none left. So: push one entry the
// moment any overlay opens, and have popstate close that overlay instead
// of letting the "navigation" happen. There's no single choke point
// where every overlay opens (each sets its own .open class from its own
// call site), so a MutationObserver arms this reactively rather than
// hooking every open*() function individually.
function anyOverlayOpen() {
    return !!document.querySelector('.event-modal-backdrop.open, .calendar-menu.open, #event-popover.open, #search-results.open, #sidebar-backdrop.open, #utility-bar.searching, .pg-more-list:not([hidden])');
}

// FullCalendar's "+N" list has no close of its own to call, only its button,
// and leaves the page a moment after that is pressed. Marked hidden at once -
// the theme goes on drawing it till then - it no longer counts as open to a
// Back that is deciding whether to arm another.
function closeMoreList() {
    let list = document.querySelector('.pg-more-list:not([hidden])');
    if (!list) return;
    list.hidden = true;
    list.querySelector('button').click();
}

// history.state itself is the "armed" flag, not a hand-tracked variable -
// overlays also close via Escape/buttons/backdrop clicks, none of which
// touch history, so a separate boolean would go stale the moment one of
// those paths ran and desync from where we actually are in history.
function armOverlayBackHandling() {
    if (history.state && history.state.calendarOverlay) return;
    history.pushState({ calendarOverlay: true }, '');
}

// childList as well: the "+N" list is not a class on something already there,
// FullCalendar adds it to the body.
new MutationObserver(function () {
    if (anyOverlayOpen()) armOverlayBackHandling();
}).observe(document.body, { attributes: true, attributeFilter: ['class'], subtree: true, childList: true });

// Same idea as the overlay guard above, for the root/idle state. A page
// can't force its own hosting Activity to exit (no web API for that), so
// this can only react to a back press that has already navigated - which
// makes "confirm, then exit" a 3-press sequence (1st: toast + re-arm,
// 2nd: don't re-arm, so canGoBack() is finally false, 3rd: falls through
// to super.onBackPressed() natively). Approximate, but stays entirely
// inside this app; an exact 2-press version needs a native-side change.
let EXIT_CONFIRM_MS = 2000;
let toastEl = document.getElementById('toast');
let toastTimer = null;

// Everything the app does that has no visible result of its own says so
// here - a copy that leaves no trace on screen reads as a dead control.
function showToast(message, ms) {
    toastEl.textContent = message;
    toastEl.classList.add('visible');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () {
        toastEl.classList.remove('visible');
        toastTimer = null;
    }, ms || 2500);
}

// execCommand on a throwaway textarea, with the async API as the fallback:
// the async one needs the embedding page to grant clipboard-write to this
// cross-origin frame and is rejected outright where it hasn't been.
function copyText(text) {
    let area = document.createElement('textarea');
    area.value = text;
    area.setAttribute('readonly', '');
    area.style.position = 'fixed';
    area.style.opacity = '0';
    document.body.appendChild(area);
    area.select();
    let copied = false;
    try { copied = document.execCommand('copy'); } catch (e) { copied = false; }
    document.body.removeChild(area);
    if (copied) return Promise.resolve(true);
    if (!navigator.clipboard) return Promise.resolve(false);
    return navigator.clipboard.writeText(text).then(function () { return true; }, function () { return false; });
}
let lastIdleBackPressTime = 0;

function armExitGuard() {
    if (!(history.state && history.state.calendarRoot)) history.pushState({ calendarRoot: true }, '');
}

armExitGuard();

function handleIdleBackPress() {
    let now = Date.now();
    if (now - lastIdleBackPressTime < EXIT_CONFIRM_MS) return;
    lastIdleBackPressTime = now;
    showToast('Press back again to exit', EXIT_CONFIRM_MS);
    armExitGuard();
}

window.addEventListener('popstate', function () {
    if (!anyOverlayOpen()) {
        handleIdleBackPress();
        return;
    }
    closeTopmostOverlay();
    // Something can still be open underneath (e.g. the sidebar drawer,
    // which isn't part of the modal-priority chain above) - re-arm so
    // the next back press closes that too, instead of leaving the app
    // with it still open. Android skips an entry pushed with no tap behind
    // it, which is why what usually stacks is closed in one press above.
    if (anyOverlayOpen()) armOverlayBackHandling();
});

form.addEventListener('submit', function (e) {
    e.preventDefault();
    // The browser blocks submission on its own while the message is set;
    // this catches a form submitted before any field fired a change.
    if (!refreshRangeValidity()) {
        form.reportValidity();
        return;
    }
    let allDay = allDayInput.checked;
    let start = allDay ? startDateInput.value : new Date(startDateInput.value + 'T' + startTimeInput.value);
    let end = fromFormEnd(allDay);
    let extra = { location: locationInput.value, status: statusInput.value, description: descriptionInput.value,
        reminder: readReminderSelect(eventReminderSelect), calendarId: calendarSelectInput.value };
    // Whatever the stored file says beyond these fields travels with the entry,
    // so saving an event another client wrote does not strip it (patchIcsBlock).
    if (editingEvent && editingEvent.extendedProps.sourceLines)
        extra.sourceLines = editingEvent.extendedProps.sourceLines;
    // The dialog rebuilds the entry from the form, and what it does not carry over is lost.
    // Where a shared entry came from is not the form's to know, and without it the save
    // would go to a month of our own rather than back to the owner's file.
    if (editingEvent && editingEvent.extendedProps.sharedOwner) {
        extra.sharedOwner = editingEvent.extendedProps.sharedOwner;
        extra.sharedUid = editingEvent.extendedProps.sharedUid;
        extra.sharedWritable = editingEvent.extendedProps.sharedWritable;
        extra.sharedDetached = editingEvent.extendedProps.sharedDetached;
    }
    let recur = readRecurFromForm();
    if (recur) carryRecurSource(editingEvent ? editingEvent.extendedProps.recur : prefillRecur, recur);
    // The form has no control for dates a series lists one by one, so one with no rule
    // shows as not repeating there; saving it unchanged must not drop them.
    let editedRecur = editingEvent && editingEvent.extendedProps.recur;
    if (!recur && editedRecur && !editedRecur.freq && editScope !== 'this')
        recur = Object.assign({}, editedRecur);
    if (editingEvent && editScope === 'this' && editingEvent.extendedProps.recur) {
        excludeOccurrenceFromMaster(editingEvent);
        addAndPersist(buildPlainEventPayload(nextEventId(), titleInput.value, allDay, start, end, extra), editingEvent.id);

    } else if (editingEvent && editScope === 'following' && editingEvent.extendedProps.recur) {
        // as a drag does: the new part is built before the series is cut short
        if (recur) {
            recur.dtstart = allDay ? startDateInput.value : (startDateInput.value + 'T' + startTimeInput.value);
            let endEdited = !recurFormEndShown || recur.end !== recurFormEndShown.end
                || recur.until !== recurFormEndShown.until || recur.count !== recurFormEndShown.count;
            takeListedDatesFrom(editingEvent, recur, allDay, endEdited);
            addAndPersist(buildRecurringEventPayload(nextEventId(), titleInput.value, allDay, extra, recur, computeDurationMs(start, end, allDay)));
        } else {
            addAndPersist(buildPlainEventPayload(nextEventId(), titleInput.value, allDay, start, end, extra));
        }
        truncateMasterSeries(editingEvent);

    } else {
        // scope 'all', a plain (non-recurring) event, or a brand-new event
        let id = editingEvent ? editingEvent.id : nextEventId();
        let data;
        if (recur) {
            recur.dtstart = allDay ? startDateInput.value : (startDateInput.value + 'T' + startTimeInput.value);
            if (editingEvent && editingEvent.extendedProps.recur) {
                let was = editingEvent.extendedProps.recur;
                recur.exdates = was.exdates || [];
                recur.rdates = was.rdates || [];
                // to the series' new time of day, and into the form of its new start, all-day or timed
                if (was.dtstart) {
                    let minutes = storedMinutes(recur.dtstart) - storedMinutes(was.dtstart);
                    shiftListedDates(recur, minutes, minutes, allDay, was);
                    // a start listed as an added date as well (as a split at one lists it) goes where the start goes
                    let listedStart = recur.rdates.indexOf(shiftStored(was.dtstart, minutes, allDay));
                    if ((was.rdates || []).indexOf(was.dtstart) >= 0 && listedStart >= 0)
                        recur.rdates[listedStart] = recur.dtstart;
                }
            }
            data = buildRecurringEventPayload(id, titleInput.value, allDay, extra, recur, computeDurationMs(start, end, allDay));
        } else {
            data = buildPlainEventPayload(id, titleInput.value, allDay, start, end, extra);
        }
        if (editingEvent) removeFromGrid(editingEvent);
        addAndPersist(data);
    }

    applyCalendarVisibility();
    closeModal();
});

deleteButton.addEventListener('click', function () {
    if (!editingEvent) {
        closeModal();
        return;
    }
    let ev = editingEvent;
    let scope = editScope;
    closeModal();
    // A recurring series asks which occurrences instead - that choice is
    // itself the confirmation, so it isn't asked twice.
    if (ev.extendedProps.recur) {
        performScopedDelete(ev, scope);
    } else {
        confirmDeleteEvent(ev, function () { performScopedDelete(ev, scope); });
    }
});

calendarListEl.addEventListener('scroll', function () {
    if (document.querySelector('.calendar-menu.open')) closeAllCalendarMenus();
});

// On a short screen the column around the calendar scrolls too, and moves an
// entry from beside its details, a day from under its "+N" list and a button
// from under its menu. The details follow their entry while any of it shows -
// the app scrolls it into view, and the column's end moves as the keyboard
// goes - and close once none of it does; the list and a menu close.
// Closing hands the focus back to what opened it, which the browser would
// scroll back into view: the column stays where the scroll put it.
document.getElementById('main-column').addEventListener('scroll', function () {
    let details = popover.classList.contains('open');
    let menu = document.querySelector('.calendar-menu.open');
    let more = document.querySelector('.pg-more-list:not([hidden])');
    if (!details && !menu && !more) return;
    let at = this.scrollTop;
    let entry = details ? document.querySelector('.fc-event-selected') : null;
    let box = entry && entry.getBoundingClientRect(), view = this.getBoundingClientRect();
    if (entry && box.bottom > view.top && box.top < view.bottom) positionPopover(entry);
    else if (details) hideEventPopover();
    if (menu) closeAllCalendarMenus();
    if (more) closeMoreList();
    if (this.scrollTop !== at) this.scrollTop = at;
});

renderCalendarList();

// eventClick fires on both clicks of a double-click - the first click's
// popover is deferred behind a short timer, a second click cancels it
// and opens edit instead. Desktop-only (see isTouchDevice).
let eventClickTimer = null;

// Breezy right-aligns the time label on a day-grid (Month/Year) chip; these
// two put it flush left, ahead of the title. Split in half deliberately:
// this one only measures, the writes happen in a second pass, so a hundred
// chips cost one layout between them instead of one each.
function planDayGridEventLayout(el) {
    if (el.dataset.eventAllDay === '1') return null;
    let wrapper = el.firstElementChild;
    if (!wrapper) return null;
    let divs = Array.prototype.filter.call(wrapper.children, function (c) { return c.tagName === 'DIV'; });
    if (!divs.length) return null;
    // Identified by the app's own class (eventTimeClass), not position
    // (divs[0]/divs[1]) - Breezy can render the time div alone before the
    // title div exists, so position is not a reliable way to tell the two apart.
    let timeEl = divs.length > 1 ? divs.find(function (d) { return d.classList.contains('pg-event-time'); }) : null;
    let titleEl = divs.find(function (d) { return d !== timeEl; });
    return {
        wrapper: wrapper,
        timeEl: timeEl,
        titleEl: titleEl,
        // Space-based, not a fixed breakpoint - only drop the time label if
        // time and title would actually overflow the cell.
        overflows: wrapper.scrollWidth > wrapper.clientWidth
    };
}

function applyPlannedEventLayout(plan) {
    plan.wrapper.style.justifyContent = 'flex-start';
    if (plan.titleEl) plan.titleEl.style.order = '2';
    if (plan.timeEl) {
        plan.timeEl.style.order = '1';
        plan.timeEl.style.display = plan.overflows ? 'none' : '';
    }
}

// Breezy re-renders a chip's contents after mount without re-firing
// eventDidMount, undoing the ordering, and no resize event marks the moment -
// so one observer on the grid (see calendar.render()) watches for the
// re-render itself and re-applies it for every chip. One observer per chip
// meant hundreds in Year, each forcing a reflow, which locked the view up for
// seconds on a phone. Passes are coalesced into one animation frame.
let dayGridLayoutPending = false;

function scheduleDayGridLayout() {
    if (dayGridLayoutPending) return;
    dayGridLayoutPending = true;
    requestAnimationFrame(function () {
        dayGridLayoutPending = false;
        applyDayGridLayout();
    });
}

function applyDayGridLayout() {
    let view = calendar.view.type;
    if (view !== 'dayGridMonth' && view !== 'multiMonthYear') return;
    let planned = [];
    document.querySelectorAll('[data-search-event-id][data-event-all-day="0"]').forEach(function (el) {
        let plan = planDayGridEventLayout(el);
        if (plan) planned.push(plan);
    });
    planned.forEach(applyPlannedEventLayout);
}

// On a phone the title is in the bar above (#phone-title) and the five view
// tabs are one menu (#view-menu): neither fits beside the arrows in one row.
function toolbarFor(phone) {
    return phone ? { left: 'prev,today,next', center: '', right: 'viewMenu' } : {
        left: 'prev,today,next',
        center: 'title',
        right: 'multiMonthYear,dayGridMonth,timeGridWeek,timeGridDay,listWeek'
    };
}

let VIEW_NAMES = { multiMonthYear: 'Year', dayGridMonth: 'Month', timeGridWeek: 'Week',
    timeGrid3Day: '3 days', timeGridDay: 'Day', listWeek: 'Agenda' };

// The calendar opens on the view it was last left on, on this device, as the
// Address Book does with its book. A week is 3 days on a phone (see below).
let rememberedView = null;
try { rememberedView = localStorage.getItem('calendar.view'); } catch (e) {}
// Not the one the width picks by itself, at the start or as a narrow frame widens: kept is a view
// shown once the calendar has been used.
let viewChosen = rememberedView != null;
['pointerdown', 'keydown', 'click'].forEach(function (type) {
    window.addEventListener(type, function () { viewChosen = true; }, { capture: true, once: true });
});
if (!VIEW_NAMES.hasOwnProperty(rememberedView)) rememberedView = null;
else if (rememberedView === 'timeGridWeek' && PHONE_QUERY.matches) rememberedView = 'timeGrid3Day';
else if (rememberedView === 'timeGrid3Day' && !PHONE_QUERY.matches) rememberedView = 'timeGridWeek';

let calendarEl = document.getElementById('calendar');
let calendar = new FullCalendar.Calendar(calendarEl, {
    // A phone opens on the Agenda: a month of names at 50px a day is
    // unreadable there, and a list is not.
    initialView: rememberedView || (PHONE_QUERY.matches ? 'listWeek' : 'dayGridMonth'),
    locale: APP_LOCALE,
    headerToolbar: toolbarFor(PHONE_QUERY.matches),
    toolbarElements: { viewMenu: function () { return { domNodes: [viewMenuWrap] }; } },
    views: {
        // The phone's week: seven columns of 50px hold no title. Its range
        // names the days, as three of them are rarely a whole month. A block
        // says when it starts; "10:00-12:30" is wider than a phone's column,
        // and its height against the hours says when it ends. Entries that
        // overlap show the first one whole and a "+N" for the rest, rather
        // than slivers of a column too narrow to share.
        timeGrid3Day: { type: 'timeGrid', duration: { days: 3 }, eventMaxStack: 1,
            displayEventEnd: false }
    },
    // "Agenda" is the more familiar name other calendar apps use for
    // this exact view, vs. FullCalendar's generic default "list".
    // Flat listText, not a nested buttonText: { list: ... } - this
    // vendored v7 build has no such nested option (see README).
    listText: 'Agenda',
    height: '100%',
    firstDay: 1,
    weekNumbers: true,
    // Rows keep one height and a busy day gets a "+N more" that opens the
    // day - the same fallback Year already uses. Without this a single
    // four-event day stretches its whole week to twice the others.
    dayMaxEvents: true,
    navLinks: true,
    // FullCalendar picks the view a day link opens from the toolbar's
    // buttons, and the phone's toolbar has none (toolbarFor).
    navLinkDayClick: 'timeGridDay',
    // The same for a week number, and the phone's week is 3 days.
    navLinkWeekClick: function (date) {
        calendar.changeView(PHONE_NOW.matches ? 'timeGrid3Day' : 'timeGridWeek', date);
    },
    nowIndicator: true,
    // Events are added by the host bridge once Calendar.vue sends `load`.
    eventClass: function (info) {
        let kind = info.event.extendedProps.isTask
            ? (info.event.extendedProps.completed ? 'fc-task fc-task-done' : 'fc-task')
            : (info.event.extendedProps.status === 'cancelled' ? 'fc-event-cancelled' : '');
        // A block too short for two lines keeps its title and drops its time,
        // which the axis beside it shows, but in Day (calendar.css).
        return info.isShort ? kind + ' pg-short' : kind;
    },
    // Breezy's own classes are hashed; these are the app's.
    eventTimeClass: 'pg-event-time',
    eventTitleClass: 'pg-event-title',
    columnMoreLinkClass: 'pg-more',
    popoverClass: 'pg-more-list',
    // FullCalendar opens a day's "+N" list at its row, and a long one runs past the window's foot,
    // where the scroll that would reach it closes it: it is lifted into the window, past whose
    // height it scrolls (calendar.css). A phone's is a sheet along the bottom already.
    moreLinkClick: function () {
        requestAnimationFrame(function () {
            let list = document.querySelector('.pg-more-list:not([hidden])');
            if (!list || PHONE_QUERY.matches) return;
            let over = list.getBoundingClientRect().bottom - (window.innerHeight - 10);
            if (over > 0) list.style.top = (parseFloat(list.style.top) - over) + 'px';
        });
        return 'popover';
    },
    // The theme's half hour is 29px in a narrow Week and 33px in a wide one:
    // 33 at every width keeps an hour at 66px or more, and the short form below it.
    slotMinHeight: 33,
    // A quarter of an hour is 16.5px of grid; its block is drawn tall enough
    // for a line of title inside the theme's 4px insets.
    eventMinHeight: 24,
    // Under an hour a block has no room for a line of title below its time,
    // so it takes the one-line form (the theme draws it up to 50px).
    eventShortHeight: 64,
    // The first hour's label is centred on its line; a little earlier keeps
    // it from being cut in half at the top of the grid.
    scrollTime: '05:45:00',
    eventDidMount: function (info) {
        info.el.dataset.searchEventId = info.event.id;
        info.el.dataset.eventAllDay = info.event.allDay ? '1' : '0';
        paintEventInk(info.el, info.event.backgroundColor
            || colorForCalendarId(info.event.extendedProps.calendarId));
        if (info.view.type === 'dayGridMonth' || info.view.type === 'multiMonthYear') {
            scheduleDayGridLayout();
        }
    },
    // Marks just the Month/Year day-number link (calendar.css font-size
    // rule) - dayCellDidMount only fires for day-grid cells, unlike
    // [role="link"] alone, which also matches Week's column headers,
    // Day's week-number link, and Year/Agenda's own heading links, none
    // of which should be affected.
    dayCellDidMount: function (info) {
        let link = info.el.querySelector('[role="link"]');
        // today keeps the theme's own pill, which brings its own ink with it
        if (link) link.dataset.dayNumber = info.isToday ? 'today' : (info.isOther ? 'other' : 'own');
    },
    // dateClick, not selectable/select - plain click/tap only, no drag.
    // New events get a default duration (1 hour timed, 1 day all-day).
    // Dragging an event, with a mouse. A repeating occurrence follows the
    // rule the previous calendar had: it may change time, not day (a drop on
    // another day snaps back), and then it asks which occurrences move.
    editable: canDragEvents,
    eventAllow: function (span, ev) { return dragAllowed(ev, span.start); },
    eventDrop: function (info) { handleDragChange(info); },
    eventResize: function (info) { handleDragChange(info); },
    dateClick: function (info) {
        // Same condition that shows the New button: nothing to create into otherwise.
        if (isGuestSession || defaultCalendarId() == null) return;
        let endDate = info.allDay ? addDays(info.date, 1) : new Date(info.date.getTime() + 60 * 60 * 1000);
        openModal('create', { date: info.date, endDate: endDate, allDay: info.allDay });
    },
    eventClick: function (info) {
        info.jsEvent.stopPropagation();
        // A task on the grid is a view of the task, so it opens the task
        // dialog directly - the event popover's actions do not apply to it.
        if (info.event.extendedProps.isTask) {
            let task = getTaskById(info.event.id);
            if (task) openTaskModal('edit', task);
            return;
        }
        if (isTouchDevice) {
            showEventPopover(info.event, info.el);
            return;
        }
        if (eventClickTimer) {
            clearTimeout(eventClickTimer);
            eventClickTimer = null;
            hideEventPopover();
            openEditFor(info.event);
            return;
        }
        eventClickTimer = setTimeout(function () {
            eventClickTimer = null;
            showEventPopover(info.event, info.el);
        }, 300);
    },
    // Replaces the title's (FullCalendar's own role="heading") text with
    // one keyboard-reachable .goto-date-trigger span, on every render.
    // Reads arg.view.title, not heading.textContent - once this handler
    // has replaced the heading's children once, FullCalendar's vdom no
    // longer finds the plain text node it expects there and silently
    // stops updating it (datesSet itself still fires correctly either way).
    datesSet: function (arg) {
        // Which view is on screen, for the rules that only apply to one of
        // them - the week number is Month's alone, since Year draws
        // twelve grids side by side and has no width to spare.
        calendarEl.dataset.view = arg.view.type;
        // the month Year scrolls to, till it is scrolled (see calendar.render())
        yearScrolledTo = toDateInputValue(calendar.getDate()).slice(0, 7);
        if (viewChosen) try { localStorage.setItem('calendar.view', arg.view.type); } catch (e) {}
        phoneTitle.textContent = phoneTitleText(arg.view);
        phoneTitle.setAttribute('aria-label', phoneTitle.textContent + ', go to date');
        viewMenuLabel.textContent = VIEW_NAMES[arg.view.type] || '';
        viewMenuButton.setAttribute('aria-label', viewMenuLabel.textContent + ', change view');
        viewMenu.querySelectorAll('[data-view]').forEach(function (item) {
            if (item.dataset.view === arg.view.type) item.setAttribute('aria-current', 'true');
            else item.removeAttribute('aria-current');
        });
        // Non-recurring events are stored per month, so any month scrolled
        // into view has to be fetched before its events can appear.
        requestMonthsIfMissing(arg.start, arg.end);
        makeTitleGotoDate(arg.view.title);
        let now = new Date();
        agendaPlace = arg.view.type !== 'listWeek' ? null
            : (arg.start <= now && now < arg.end ? 'today' : 'start');
        requestAnimationFrame(placeAgenda);
    }
});

// The Agenda opens at today, as a phone's calendar does, rather than at the
// start of its week, where today can be days of entries down; another week
// opens at its start, not as far down as the last one was scrolled. Entries
// come after their range, so the list is placed again when a load finishes,
// until it is touched. An entry the app brings into view stays there instead.
let agendaPlace = null;
['pointerdown', 'wheel', 'keydown'].forEach(function (type) {
    calendarEl.addEventListener(type, function () { agendaPlace = null; }, { passive: true });
});

function placeAgenda() {
    let list = calendar.view.type === 'listWeek' && agendaPlace
        && scrollerOf(calendarEl.querySelector('[role="listitem"]'));
    if (!list) return;
    if (agendaPlace.entry) {
        let el = findEventAnchorEl(agendaPlace.entry);
        let box = el && el.getBoundingClientRect(), view = list.getBoundingClientRect();
        if (!el || (box.top >= view.top && box.bottom <= view.bottom)) return;
        list.scrollTop += (box.top + box.bottom) / 2 - (view.top + view.bottom) / 2;
        if (popover.classList.contains('open')) positionPopover(el);
        return;
    }
    // today, or the day gone to or shown when a refresh was asked for
    let target = agendaPlace === 'today' ? toDateInputValue(new Date()) : agendaPlace;
    // a day with nothing on it has no heading, so the next one that has stands in for it, and
    // with none after it the list ends at the day nearest it; the first day stays at the very
    // top, above its margin, where a pull to refresh starts
    let day = agendaPlace !== 'start' && Array.from(list.querySelectorAll('[role="listitem"] > [data-date]'))
        .find(function (el) { return el.dataset.date >= target; });
    list.scrollTop = agendaPlace === 'start' || (day && !day.parentElement.previousElementSibling) ? 0
        : !day ? list.scrollHeight
        : list.scrollTop + day.parentElement.getBoundingClientRect().top - list.getBoundingClientRect().top;
}

// What an element of the view scrolls in, if anything does.
function scrollerOf(el) {
    for (el = el && el.parentElement; el && el !== calendarEl; el = el.parentElement) {
        if (el.scrollHeight > el.clientHeight && /auto|scroll/.test(getComputedStyle(el).overflowY)) return el;
    }
    return null;
}

// The phone's bar holds about half of the toolbar's title, so a range of days
// is written short there, as the lists write a date: short months, and the
// year only when it is not this one. "Nov 30 – Dec 6" fits a 360px phone
// where "November 30 – December 6, 2026" loses its second half.
function phoneTitleText(view) {
    if (view.type === 'dayGridMonth' || view.type === 'multiMonthYear') return view.title;
    // currentEnd is the first day after the range
    let last = new Date(view.currentEnd.getTime() - 1);
    let thisYear = new Date().getFullYear();
    // a range across the new year is too long with its days for a phone's title
    let format = view.currentStart.getFullYear() !== last.getFullYear() ? PHONE_RANGE_MONTHS_FORMAT
        : (last.getFullYear() === thisYear ? PHONE_RANGE_FORMAT : PHONE_RANGE_YEAR_FORMAT);
    return format.formatRange(view.currentStart, last);
}

// The title opens go-to-date. FullCalendar draws it as plain text, again on
// every change of range and whenever the toolbar is swapped (the phone's
// header), so the button is put back each time.
function makeTitleGotoDate(text) {
    let heading = calendarEl.querySelector('[role="heading"]');
    if (!heading) return;
    heading.innerHTML = '';
    let trigger = document.createElement('span');
    trigger.className = 'goto-date-trigger';
    trigger.textContent = text;
    trigger.setAttribute('role', 'button');
    trigger.setAttribute('aria-haspopup', 'dialog');
    // The title re-renders as the dialog's own fields move the grid.
    trigger.setAttribute('aria-expanded', String(gotoDateBackdrop.classList.contains('open')));
    trigger.tabIndex = 0;
    trigger.setAttribute('aria-label', text + ', go to date');
    heading.appendChild(trigger);
}

fillReminderChoices(eventReminderSelect);
fillReminderChoices(taskReminderSelect);

// FullCalendar's short times read well on a 12-hour clock - "7AM" down the
// side, "9a" on a chip - but come out as "07" and "09" on a 24-hour one,
// which say nothing on their own; there they are written in full.
if (!TIME_FORMAT.resolvedOptions().hour12) {
    let clock = { hour: '2-digit', minute: '2-digit', hour12: false };
    calendar.setOption('slotHeaderFormat', clock);
    calendar.setOption('eventTimeFormat', clock);
}

// Year keeps the pixels it was scrolled to as its width changes, where a column more or fewer
// puts another month: once the width settles it goes back to the month instead. Before
// render(), whose datesSet sets the month; not while the width settles, when the months move.
let yearScrolledTo = null, yearWidthNow = calendarEl.clientWidth, yearSettle = null;
calendarEl.addEventListener('scroll', function (e) {
    if (calendar.view.type !== 'multiMonthYear' || yearSettle) return;
    let top = e.target.getBoundingClientRect().top;
    let months = Array.from(e.target.querySelectorAll('[role=listitem] > [data-date]'));
    let month = months.find(function (el) {
        return el.parentElement.getBoundingClientRect().bottom > top + 1;
    });
    // One further along the same row stays: going to a month scrolls to the start of its row. So
    // does one on screen below it at the very end, where the year can't scroll it up to the top.
    let kept = months.find(function (el) { return el.dataset.date === yearScrolledTo; });
    let rowTop = function (el) { return Math.round(el.parentElement.getBoundingClientRect().top); };
    let atEnd = e.target.scrollTop + e.target.clientHeight >= e.target.scrollHeight - 1;
    if (month && ! (kept && (rowTop(kept) === rowTop(month) || atEnd && rowTop(kept) > rowTop(month) && rowTop(kept) < e.target.getBoundingClientRect().bottom)))
        yearScrolledTo = month.dataset.date;
}, { capture: true, passive: true });
new ResizeObserver(function () {
    if (calendarEl.clientWidth === yearWidthNow) return;
    yearWidthNow = calendarEl.clientWidth;
    clearTimeout(yearSettle);
    yearSettle = setTimeout(function () {
        yearSettle = null;
        if (calendar.view.type !== 'multiMonthYear' || ! yearScrolledTo) return;
        // the day itself in its own month, or Week and Day would then open at the 1st. Another
        // month scrolled to becomes the date, at its 1st: going to a date is what puts Year back.
        let at = calendar.getDate();
        calendar.gotoDate(toDateInputValue(at).slice(0, 7) === yearScrolledTo ? at : yearScrolledTo + '-01');
    }, 300);
}).observe(calendarEl);
calendar.render();
// Year scrolls to this month as it mounts, but as the first view it can do so before it
// knows its width, and the months then move: so once the grid has a width, it goes to
// the date again, as Today does.
if (calendar.view.type === 'multiMonthYear') {
    let yearWidth = new ResizeObserver(function () {
        if (calendarEl.clientWidth === 0) return;
        yearWidth.disconnect();
        if (calendar.view.type === 'multiMonthYear') calendar.gotoDate(calendar.getDate());
    });
    yearWidth.observe(calendarEl);
}
// childList/characterData only, never attributes: the pass writes styles of
// its own, and observing those would loop.
new MutationObserver(scheduleDayGridLayout)
    .observe(calendarEl, { childList: true, subtree: true, characterData: true });
applyCalendarVisibility();

// Approximates a slide transition: jump #calendar to an offset position
// with the transition disabled, swap in the new view while still offset,
// then re-enable the transition and animate back to rest.
function freezeForViewTransition(direction) {
    calendarEl.style.transition = 'none';
    calendarEl.style.opacity = '.4';
    calendarEl.style.transform = 'translateX(' + (direction === 'next' ? 20 : -20) + 'px)';
    calendarEl.offsetHeight; // force reflow so the jump above isn't itself animated
}

function settleViewTransition() {
    calendarEl.style.transition = 'transform .2s ease-out, opacity .2s ease-out';
    calendarEl.style.opacity = '1';
    calendarEl.style.transform = 'translateX(0)';
}

// Shared by search-result jumps and the go-to-date picker: same slide
// transition as swipe/Previous/Next, but only when the target actually
// falls outside the view currently on screen.
function gotoDateWithTransition(jumpDate) {
    let direction = jumpDate < calendar.view.activeStart ? 'prev'
        : (jumpDate >= calendar.view.activeEnd ? 'next' : null);
    if (direction) freezeForViewTransition(direction);
    calendar.gotoDate(jumpDate);
    if (direction) settleViewTransition();
    // the Agenda at the day gone to, rather than at its week's start
    if (calendar.view.type === 'listWeek') {
        agendaPlace = toDateInputValue(jumpDate);
        requestAnimationFrame(placeAgenda);
    }
}

// Swipe left/right to go to the next/previous view, and pull down from the
// top to refresh. touchend only, never preventDefault, so neither interferes
// with vertical scrolling: a pull counts only when every scroller under the
// finger was already at its top, so dragging a time grid down to see earlier
// hours is still a scroll and not a refresh.
let touchStartX = null;
let touchStartY = null;
let touchFromTop = false;
let SWIPE_MIN_DISTANCE = 50;
let PULL_MIN_DISTANCE = 80;

function scrolledToTop(target) {
    // all the way up: on a short screen the column around the calendar scrolls as well
    for (let el = target; el; el = el.parentElement) {
        if (el.scrollTop > 0) return false;
    }
    return true;
}

function isPull(touch) {
    let deltaX = touch.clientX - touchStartX;
    let deltaY = touch.clientY - touchStartY;
    return touchFromTop && deltaY >= PULL_MIN_DISTANCE && Math.abs(deltaX) < deltaY;
}

calendarEl.addEventListener('touchstart', function (e) {
    if (e.touches.length !== 1) return;
    touchStartX = e.touches[0].clientX;
    touchStartY = e.touches[0].clientY;
    touchFromTop = scrolledToTop(e.target);
}, { passive: true });

calendarEl.addEventListener('touchmove', function (e) {
    if (touchStartX === null || e.touches.length !== 1) return;
    pullHint.hidden = !isPull(e.touches[0]);
}, { passive: true });

calendarEl.addEventListener('touchend', function (e) {
    if (touchStartX === null) return;
    let touch = e.changedTouches[0];
    let deltaX = touch.clientX - touchStartX;
    let deltaY = touch.clientY - touchStartY;
    let pulled = isPull(touch);
    touchStartX = null;
    pullHint.hidden = true;
    if (pulled) {
        requestRefresh();
        return;
    }
    if (Math.abs(deltaX) < SWIPE_MIN_DISTANCE || Math.abs(deltaX) < Math.abs(deltaY)) return;
    freezeForViewTransition(deltaX < 0 ? 'next' : 'prev');
    if (deltaX < 0) calendar.next(); else calendar.prev();
    settleViewTransition();
}, { passive: true });

// Same slide transition as swipe, for Today/Previous/Next. Breezy hashes
// FullCalendar's own class names, so Today is matched by button text and
// Previous/Next by their aria-label prefix ("Previous <Unit>"/"Next
// <Unit>"). Capture phase: needs to freeze #calendar before FullCalendar's
// own bubble-phase click handler re-renders the view.
calendarEl.addEventListener('click', function (e) {
    let btn = e.target.closest('button');
    if (!btn) return;
    let ariaLabel = btn.getAttribute('aria-label') || '';
    let direction = null;
    if (btn.textContent.trim() === 'Today') {
        let now = new Date();
        if (now < calendar.view.activeStart) direction = 'prev';
        else if (now >= calendar.view.activeEnd) direction = 'next';
    } else if (ariaLabel.indexOf('Previous') === 0) {
        direction = 'prev';
    } else if (ariaLabel.indexOf('Next') === 0) {
        direction = 'next';
    }
    if (!direction) return;
    freezeForViewTransition(direction);
    setTimeout(settleViewTransition, 0);
}, true);

// Delegated (title re-renders on every navigation, see datesSet above) -
// mouse/touch via click, keyboard via Enter/Space since it's a real
// tabbable role="button" now, not a native <button>. Re-activating the
// trigger while the picker is open closes it, rather than re-opening it
// in place (which read as broken).
function toggleGotoDatePicker(trigger) {
    closeAllCalendarMenus();
    openGotoDatePicker(trigger);
}

calendarEl.addEventListener('click', function (e) {
    let trigger = e.target.closest('.goto-date-trigger');
    if (trigger) toggleGotoDatePicker(trigger);
});
calendarEl.addEventListener('keydown', function (e) {
    let trigger = e.target.closest('.goto-date-trigger');
    if ((e.key === 'Enter' || e.key === ' ') && trigger) {
        e.preventDefault();
        toggleGotoDatePicker(trigger);
    }
});

// --- The phone's header ------------------------------------------------
// One row of ☰, the range, search, + and ⋯ above one of the arrows, Today and
// the view (toolbarFor). Crossing the breakpoint - a rotated tablet, a resized
// window - swaps the toolbar, and Week and 3 days for each other. The entry
// whose details it closes is kept, for a frame sized late (below).
let shownAtCrossing = null;
PHONE_QUERY.addEventListener('change', function () {
    closeAllCalendarMenus();
    closeSearchResults();
    foldSearch();
    // open details were placed for the other layout: a sheet, or beside their entry
    shownAtCrossing = popover.classList.contains('open') ? popoverEvent : null;
    if (shownAtCrossing) hideEventPopover();
    closeMoreList();
    calendar.setOption('headerToolbar', toolbarFor(PHONE_QUERY.matches));
    makeTitleGotoDate(calendar.view.title);
    let type = calendar.view.type;
    if (PHONE_QUERY.matches && type === 'timeGridWeek') calendar.changeView('timeGrid3Day');
    else if (!PHONE_QUERY.matches && type === 'timeGrid3Day') calendar.changeView('timeGridWeek');
});

// The host lays the frame out in its own time, and until it has, the frame has
// no width, or less than it will: the app starts as it would on a phone. What
// the width decides at the start is decided again once the frame is wider than
// a phone, unless the calendar has been used or the phone turned by then. By
// the query's own event, so the view goes with the toolbar.
if (PHONE_QUERY.matches) {
    // a phone turned is no frame sized late, whichever of its events comes first
    let orientation = function () { return screen.orientation ? screen.orientation.type : window.orientation; };
    let startedAs = orientation();
    let sized = function () {
        if (PHONE_QUERY.matches) return;
        used();
        if (orientation() !== startedAs) return;
        if (window.innerWidth >= 1200) sidebar.classList.remove('collapsed');
        if (!rememberedView && calendar.view.type === 'listWeek') calendar.changeView('dayGridMonth');
        // Year's months have moved under it since it scrolled (see calendar.render())
        if (calendar.view.type === 'multiMonthYear') calendar.gotoDate(calendar.getDate());
        // an entry the host showed by then, from a link or a reminder, is shown again
        if (shownAtCrossing) showRequestedEntry(shownAtCrossing.id, shownAtCrossing.start || new Date());
    };
    let used = function () {
        PHONE_QUERY.removeEventListener('change', sized);
        window.removeEventListener('pointerdown', used, true);
        window.removeEventListener('keydown', used, true);
    };
    PHONE_QUERY.addEventListener('change', sized);
    window.addEventListener('pointerdown', used, true);
    window.addEventListener('keydown', used, true);
}

// A menu on the body stays where it opened, so a change of width - a phone
// turned on its side - closes it. Not of height: the keyboard going away
// under the tap that opened the menu changes that.
let menuWindowWidth = window.innerWidth;
window.addEventListener('resize', function () {
    if (window.innerWidth === menuWindowWidth) return;
    menuWindowWidth = window.innerWidth;
    closeAllCalendarMenus();
    // a one-line field in an open dialog wraps anew at the new width
    document.querySelectorAll('.event-modal-backdrop.open textarea.one-line').forEach(fitOneLine);
});

phoneTitle.addEventListener('click', function () {
    toggleGotoDatePicker(phoneTitle);
});

viewMenuButton.addEventListener('click', function () {
    let wasOpen = viewMenu.classList.contains('open');
    closeAllCalendarMenus();
    if (wasOpen) return;
    openCalendarRowMenu(viewMenu, viewMenuButton);
    viewMenuButton.setAttribute('aria-expanded', 'true');
    // on the body, the menu is last in the tab order; the keyboard goes to it
    (viewMenu.querySelector('[aria-current]') || viewMenu.querySelector('button')).focus();
});

viewMenu.addEventListener('click', function (e) {
    let item = e.target.closest('[data-view]');
    if (!item) return;
    closeAllCalendarMenus();
    calendar.changeView(item.dataset.view);
});

// Search folds into a button on a phone and opens over the bar; it folds back
// once it is left with nothing typed in it, a result is picked, or Escape or
// Back is pressed. What was typed stays for the next time it opens.
function foldSearch() {
    // the field is about to be hidden; the keyboard goes back to its button
    let focusBack = utilityBar.classList.contains('searching') && searchBar.contains(document.activeElement);
    utilityBar.classList.remove('searching');
    if (focusBack) searchOpenButton.focus();
}

searchOpenButton.addEventListener('click', function () {
    utilityBar.classList.add('searching');
    searchInput.focus();
});

searchInput.addEventListener('blur', function () {
    if (!searchInput.value) foldSearch();
});

popover.addEventListener('keydown', function (e) {
    if (e.key === 'Tab' && PHONE_NOW.matches) keepTabIn(e, popover);
});

popoverCopyLocationButton.addEventListener('click', function () {
    if (!popoverEvent) return;
    copyText(popoverEvent.extendedProps.location || '').then(function (copied) {
        showToast(copied ? 'Address copied' : "Couldn't copy the address");
    });
    popoverCopyLocationButton.focus();
});

// ===== Tasks =====

function getTaskById(id) {
    return tasks.find(function (t) { return t.id === id; }) || null;
}

// A dated task is drawn on the grid as an all-day item; an undated one has
// no place there. A completed one is only drawn while completed tasks are
// being shown, so ticking one off clears it from the grid too.
function syncTaskEvent(task) {
    let existing = calendar.getEventById(task.id);
    if (existing) existing.remove();
    if (!task.due || (task.completed && !showCompletedTasks)) return;
    calendar.addEvent({
        id: task.id,
        title: task.title,
        start: task.due,
        allDay: task.dueAllDay,
        // Tasks are completed or edited, never dragged to a new date - the
        // grid is a view of them, not the place they are managed.
        editable: false,
        color: colorForCalendarId(task.calendarId),
        extendedProps: {
            isTask: true,
            calendarId: task.calendarId,
            completed: task.completed
        }
    });
}

function syncAllTaskEvents() {
    // One render for all of them, as a bucket of events gets, rather than one per task.
    calendar.batchRendering(function () {
        tasks.forEach(syncTaskEvent);
    });
    applyCalendarVisibility();
}

function persistTask(task) {
    if (isGuestSession || !isCalendarWritable(task.calendarId)) return;
    scheduleReminders();
    let previous = taskCalendars[task.id];
    // Moved to another calendar: its file moved directory, so drop the old
    // copy or it reloads later as a duplicate. After the save, as persistEvent does.
    let moved = previous && previous !== task.calendarId;
    hostSend(Object.assign({ type: 'save' }, taskSavePayload(task), moved ? { movedFrom: { calendarName: previous } } : {}));
    if (moved)
        hostSend({ type: 'delete', isTask: true, calendarName: previous, Id: task.id });
    taskCalendars[task.id] = task.calendarId;
}

function deleteTask(task) {
    if (isGuestSession || !isCalendarWritable(task.calendarId)) return;
    deletedSinceLoad[task.id] = true;
    scheduleReminders();
    hostSend({ type: 'delete', isTask: true, calendarName: taskCalendars[task.id] || task.calendarId, Id: task.id });
    delete taskCalendars[task.id];
    tasks = tasks.filter(function (t) { return t.id !== task.id; });
    let onGrid = calendar.getEventById(task.id);
    if (onGrid) onGrid.remove();
    renderTaskList();
}

function toggleTaskCompleted(task) {
    if (isGuestSession || !isCalendarWritable(task.calendarId)) return;
    let nextDue = task.completed ? null : nextTaskOccurrence(task);
    if (nextDue) {
        // Ticking off one round of a repeating task starts the next, rather
        // than closing the task for good. Its start moves on with it.
        if (task.start) task.start.date = plusWallClock(task.start.date, wallClockMs(task.due, nextDue, task.dueAllDay));
        task.due = nextDue;
        // A rule limited to N occurrences has one fewer left. The file
        // anchors the rule at DUE, which has just moved, so the count has to
        // move with it or the series would start over on the next read.
        if (task.recur.end === 'count' && task.recur.count > 1) {
            task.recur = Object.assign({}, task.recur, { count: task.recur.count - 1, dtstart: null });
        }
        showToast('Next: ' + formatTaskDue(task));
        persistTask(task);
        syncTaskEvent(task);
        renderTaskList();
        return;
    }
    task.completed = !task.completed;
    task.completedAt = task.completed ? new Date() : null;
    // Ticking it off, or un-ticking it, is this app saying how far along it is - so what
    // another client said no longer holds.
    task.percentComplete = task.completed ? '100' : null;
    persistTask(task);
    syncTaskEvent(task);
    renderTaskList();
}

// Midnight today, the boundary every "overdue" and "due today" test uses.
function startOfToday() {
    let now = new Date();
    return new Date(now.getFullYear(), now.getMonth(), now.getDate());
}

// Overdue first, then today, then the rest by date, then the undated ones.
// That is the order of urgency, and the order every task list uses.
function groupedTasks() {
    let today = startOfToday();
    let tomorrow = addDays(today, 1);
    let groups = [
        { key: 'overdue', label: 'Overdue', items: [] },
        { key: 'today', label: 'Today', items: [] },
        { key: 'upcoming', label: 'Upcoming', items: [] },
        { key: 'undated', label: 'No date', items: [] }
    ];
    let visible = tasks.filter(function (t) {
        if (t.completed && !showCompletedTasks) return false;
        return isCalendarVisible(t.calendarId);
    });
    visible.forEach(function (task) {
        if (!task.due) groups[3].items.push(task);
        else if (task.due < today) groups[0].items.push(task);
        else if (task.due < tomorrow) groups[1].items.push(task);
        else groups[2].items.push(task);
    });
    let byDueThenTitle = function (a, b) {
        if (a.due && b.due && a.due.getTime() !== b.due.getTime()) return a.due - b.due;
        return a.title.localeCompare(b.title);
    };
    groups.forEach(function (g) { g.items.sort(byDueThenTitle); });
    return groups.filter(function (g) { return g.items.length > 0; });
}

function formatTaskDue(task) {
    if (!task.due) return '';
    let today = startOfToday();
    let dayDiff = Math.round((new Date(task.due.getFullYear(), task.due.getMonth(), task.due.getDate()) - today) / 86400000);
    let day = dayDiff === 0 ? 'Today' : (dayDiff === 1 ? 'Tomorrow' : (dayDiff === -1 ? 'Yesterday' :
        task.due.toLocaleDateString(APP_LOCALE, { month: 'short', day: 'numeric',
            year: task.due.getFullYear() === today.getFullYear() ? undefined : 'numeric' })));
    return task.dueAllDay ? day : day + ' ' + task.due.toLocaleTimeString(APP_LOCALE, { hour: 'numeric', minute: '2-digit' });
}

function renderTaskList() {
    taskList.innerHTML = '';
    let groups = groupedTasks();
    let openCount = tasks.filter(function (t) { return !t.completed && isCalendarVisible(t.calendarId); }).length;
    taskCountBadge.textContent = openCount > 0 ? String(openCount) : '';
    if (!groups.length) {
        let empty = document.createElement('p');
        empty.className = 'task-empty';
        empty.textContent = showCompletedTasks ? 'No tasks' : 'No open tasks';
        taskList.appendChild(empty);
        return;
    }
    groups.forEach(function (group) {
        let heading = document.createElement('h3');
        heading.className = 'task-group-heading';
        if (group.key === 'overdue') heading.classList.add('task-group-heading--overdue');
        heading.textContent = group.label;
        taskList.appendChild(heading);
        group.items.forEach(function (task) {
            taskList.appendChild(taskRow(task));
        });
    });
}

function taskRow(task) {
    let row = document.createElement('div');
    row.className = 'task-row' + (task.completed ? ' task-row--done' : '');

    let box = document.createElement('input');
    box.type = 'checkbox';
    box.className = 'task-check';
    box.checked = task.completed;
    box.disabled = !isCalendarWritable(task.calendarId);
    box.setAttribute('aria-label', (task.completed ? 'Mark not done: ' : 'Mark done: ') + task.title);
    box.addEventListener('change', function () { toggleTaskCompleted(task); });
    row.appendChild(box);

    // A button, not a click handler on the row: the row holds a checkbox of
    // its own, and nesting one control inside another is neither reachable
    // by keyboard nor announced correctly.
    let open = document.createElement('button');
    open.type = 'button';
    open.className = 'task-open';
    let title = document.createElement('span');
    title.className = 'task-title';
    title.textContent = task.title;
    open.appendChild(title);
    let due = formatTaskDue(task);
    if (due) {
        let meta = document.createElement('span');
        meta.className = 'task-due';
        if (!task.completed && task.due < startOfToday()) meta.classList.add('task-due--overdue');
        meta.textContent = due;
        open.appendChild(meta);
    }
    open.addEventListener('click', function () { openTaskModal('edit', task); });
    row.appendChild(open);

    let dot = document.createElement('span');
    dot.className = 'task-dot';
    dot.style.backgroundColor = calendarColorFor(task.calendarId);
    dot.title = task.calendarId;
    row.appendChild(dot);
    return row;
}

function calendarColorFor(calendarId) {
    let cal = getCalendarById(calendarId);
    return cal ? cal.color : DEFAULT_CALENDAR_COLOR;
}

// --- Task dialog ---

function applyTaskDueVisibility() {
    let dated = taskHasDueInput.checked;
    taskDueFields.style.display = dated ? '' : 'none';
    taskDueTimeInput.style.display = taskDueAllDayInput.checked ? 'none' : '';
    // A repeat and a reminder both count from the due date, so they arrive
    // with it rather than sitting there greyed out with nothing to say why.
    taskWhenFields.style.display = dated ? '' : 'none';
    if (!dated) {
        taskRepeatFreqInput.value = '';
        showReminderIn(taskReminderSelect, null);
    }
    updateTaskRepeatVisibility();
}

function openTaskModal(mode, task) {
    editingTaskId = mode === 'edit' ? task.id : null;
    taskModalHeading.textContent = mode === 'edit' ? 'Edit task' : 'New task';
    taskTitleInput.value = mode === 'edit' ? task.title : '';
    taskDescriptionInput.value = mode === 'edit' ? task.description : '';
    showReminderIn(taskReminderSelect, mode === 'edit' ? task.reminder : null);
    populateTaskRepeatForm(mode === 'edit' ? task.recur : null);
    renderCalendarSelectOptions(mode === 'edit' ? task.calendarId : null, taskCalendarSelect);

    let due = mode === 'edit' ? task.due : null;
    let base = due || new Date();
    taskHasDueInput.checked = !!due;
    taskDueAllDayInput.checked = mode === 'edit' ? task.dueAllDay : true;
    taskDueDateInput.value = toDateInputValue(base);
    taskDueTimeInput.value = toTimeInputValue(base);
    applyTaskDueVisibility();

    let writable = mode === 'edit' ? isCalendarWritable(task.calendarId) : defaultCalendarId() != null;
    [taskTitleInput, taskCalendarSelect, taskHasDueInput, taskDueDateInput, taskDueTimeInput,
        taskDueAllDayInput, taskDescriptionInput].forEach(function (el) {
        el.disabled = !writable;
    });
    [taskReminderSelect, taskRepeatFreqInput, taskRepeatIntervalInput].forEach(function (el) {
        el.disabled = !writable;
    });
    taskSaveButton.style.display = writable ? '' : 'none';
    taskDeleteButton.style.display = (writable && mode === 'edit') ? '' : 'none';
    taskCancelButton.textContent = writable ? 'Cancel' : 'Close';

    // Same reason the calendar dialog does it: on mobile the sidebar is a
    // drawer above the modal, and this dialog is opened from inside it.
    closeSidebar();
    openDialog(taskModalBackdrop, writable ? taskTitleInput : null);
    formOpenedWith = formState(taskModalBackdrop);
}

function closeTaskModal() {
    closeDialog(taskModalBackdrop);
    editingTaskId = null;
}

// The due date is read from the two inputs only when the checkbox says
// there is one - a task without a date is the normal case, not an error.
function readTaskDueFromForm() {
    if (!taskHasDueInput.checked || !taskDueDateInput.value) return { due: null, dueAllDay: true };
    let allDay = taskDueAllDayInput.checked;
    let value = taskDueDateInput.value + 'T' + (allDay ? '00:00' : (taskDueTimeInput.value || '00:00'));
    let due = new Date(value);
    return isNaN(due.getTime()) ? { due: null, dueAllDay: true } : { due: due, dueAllDay: allDay };
}

taskForm.addEventListener('submit', function (e) {
    e.preventDefault();
    let title = taskTitleInput.value.trim();
    if (!title) return;
    let calendarId = taskCalendarSelect.value || defaultCalendarId();
    if (!calendarId) return;
    let dueParts = readTaskDueFromForm();
    let existing = editingTaskId ? getTaskById(editingTaskId) : null;
    let task = existing || { id: nextTaskId(), completed: false, completedAt: null };
    task.title = title;
    task.calendarId = calendarId;
    // An all-day task's start is a date in its file, whatever time it had before.
    if (task.start && task.due && task.dueAllDay) task.start = { date: new Date(task.start.date.setHours(0, 0, 0, 0)), allDay: true };
    // A start that would come after the new due date moves as far as the due date did.
    if (task.start && dueParts.due && task.start.date >= (dueParts.dueAllDay ? addDays(dueParts.due, 1) : dueParts.due))
        task.start.date = task.due ? plusWallClock(task.start.date, wallClockMs(task.due, dueParts.due, dueParts.dueAllDay)) : dueParts.due;
    task.due = dueParts.due;
    task.dueAllDay = dueParts.dueAllDay;
    // Nothing on screen shows a task's priority, so nothing here changes it:
    // one written elsewhere is kept, and a new task is left at normal.
    if (task.priority == null) task.priority = ICS_PRIORITY_NORMAL;
    task.reminder = task.due ? readReminderSelect(taskReminderSelect) : null;
    // A repeat needs a date to count from, so a task without one carries none.
    task.recur = task.due ? readTaskRepeatForm(existing ? existing.recur : null) : null;
    if (task.recur && !task.recur.dtstart) task.recur.dtstart = taskDueAsIcsLocal(task);
    task.description = taskDescriptionInput.value;
    if (!existing) tasks.push(task);
    persistTask(task);
    syncTaskEvent(task);
    renderTaskList();
    closeTaskModal();
});

taskDeleteButton.addEventListener('click', function () {
    let task = editingTaskId ? getTaskById(editingTaskId) : null;
    if (!task) return;
    closeTaskModal();
    openConfirmModal('Delete task "' + task.title + '"?', function () { deleteTask(task); });
});

taskCancelButton.addEventListener('click', function () { leaveForm(taskModalBackdrop, closeTaskModal); });
taskRepeatFreqInput.addEventListener('change', updateTaskRepeatVisibility);
taskHasDueInput.addEventListener('change', applyTaskDueVisibility);
taskDueAllDayInput.addEventListener('change', applyTaskDueVisibility);
taskModalBackdrop.addEventListener('click', function (e) {
    if (e.target === taskModalBackdrop) leaveForm(taskModalBackdrop, closeTaskModal);
});

// The panel is on screen before the host's load arrives; without this it
// sits as a bare heading with nothing under it.
renderTaskList();

showCompletedButton.addEventListener('click', function () {
    showCompletedTasks = !showCompletedTasks;
    showCompletedButton.setAttribute('aria-pressed', showCompletedTasks ? 'true' : 'false');
    showCompletedButton.textContent = showCompletedTasks ? 'Hide completed' : 'Show completed';
    syncAllTaskEvents();
    renderTaskList();
});

// ===== Peergos host bridge =====
// The privileged half is Calendar.vue on the parent page; this is the
// sandboxed frame. README.md carries the protocol and what is load-bearing
// about it.

// Reports whether the message went anywhere: until the host's first message
// arrives there is no window to send to, and a caller that is keeping track of
// a reply needs to know it will never come.
function hostSend(message) {
    if (!hostWindow) return false;
    hostWindow.postMessage(message, hostOrigin);
    return true;
}

// UTC, matching how the host lays out <calendar>/<year>/<month>/<id>.ics -
// local-time months would put an event in a different folder than the one
// the host later looks in.
function placementOf(ev) {
    let recur = ev.extendedProps.recur;
    let start = ev.start;
    if (recur && recur.dtstart) {
        start = new Date(recur.dtstart.indexOf('T') === -1 ? recur.dtstart + 'T00:00' : recur.dtstart);
    }
    return {
        calendarName: ev.extendedProps.calendarId,
        year: start.getUTCFullYear(),
        month: start.getUTCMonth() + 1,
        isRecurring: !!recur
    };
}

function samePlacement(a, b) {
    return !!a && !!b && a.calendarName === b.calendarName && sameFolder(a, b);
}

// The host files a series in <calendar>/recurring/ whatever its start, so only a
// single entry's month says which folder it is in. A series whose start moves to
// another month has not moved: taken for a move, the clean-up deletes the file the
// save has just written.
function sameFolder(a, b) {
    return a.isRecurring === b.isRecurring
        && (a.isRecurring || (a.year === b.year && a.month === b.month));
}

// A series' excluded and added dates name occurrences by their start. When the
// series moves, each moves with what it names, or the deleted occurrences come back
// and the added ones land where the series no longer is: an exclusion of one of the
// rule's dates as far as the rule's time of day (ruleMinutes), which stays within
// the day, as the rule's weekdays and days of the month don't move; an added date,
// or an exclusion of one, as far as the moved occurrence (addedMinutes), on into the
// next or the previous day if that is where it takes it. A start that is listed as
// an added date too is the start, and goes with the rule; so does an added date that is
// one of the rule's own dates as well. `wasRecur` is the series as it was.
function shiftListedDates(recur, ruleMinutes, addedMinutes, allDay, wasRecur) {
    let wasDtstart = wasRecur.dtstart;
    let was = { exdates: recur.exdates, rdates: recur.rdates, dtstart: wasDtstart };
    let added = recur.rdates || [];
    let move = function (s) {
        let alone = s !== wasDtstart && added.indexOf(s) >= 0 && !isRuleDate(wasRecur, s);
        return shiftStored(s, alone ? addedMinutes : ruleMinutes, allDay);
    };
    if (recur.exdates) recur.exdates = recur.exdates.map(move);
    if (recur.rdates) recur.rdates = recur.rdates.map(move);
    keepAddedDays(recur, was, allDay);
}

// Turned from timed into all-day, a day is one date, and an exclusion of it wins over
// anything else on it (RFC 5545). So an added date that was itself excluded is no
// occurrence and leaves the added ones, and an exclusion stays only where it took out one
// of the rule's own, at the series' time of day, on a day no surviving added date falls
// on. `was` holds the timed values the lists were made from, one for one.
function keepAddedDays(recur, was, allDay) {
    if (!allDay || String(was.dtstart).length === 10) return;
    let wasEx = was.exdates || [], wasAdded = was.rdates || [];
    let excludedAddition = function (s) { return wasAdded.indexOf(s) >= 0 && wasEx.indexOf(s) >= 0; };
    let seriesTime = storedMinutes(was.dtstart);
    let rdates = (recur.rdates || []).filter(function (d, i) { return !excludedAddition(wasAdded[i]); })
        .filter(function (d, i, all) { return all.indexOf(d) === i; });
    if (recur.exdates) recur.exdates = recur.exdates.filter(function (d, i) {
        return storedMinutes(wasEx[i]) === seriesTime && rdates.indexOf(d) < 0;
    });
    if (recur.rdates) recur.rdates = rdates;
}

// Minutes into its day of a stored value. A bare date is an RFC 5545 DATE, which
// has no time of day: it is at the day's start.
function storedMinutes(value) {
    let text = String(value);
    return text.length === 10 ? 0 : minutesOfDay(text.slice(11, 16));
}

// A stored value so many minutes on, in the form of an all-day or timed series. Worked
// on the text: a Date would turn a time the clocks skip into the hour after, which no
// longer names the occurrence. Into the all-day form only the date is left, as a DATE
// has no time of day.
function shiftStored(value, minutes, allDay) {
    let date = String(value).slice(0, 10);
    if (allDay) return date;
    let total = storedMinutes(value) + minutes;
    let days = Math.floor(total / 1440);
    if (days) date = toDateInputValue(addDays(dateFromInputValue(date), days));
    return date + 'T' + minutesToTimeValue(total - days * 1440);
}

// The stored start an occurrence stands for: an added date as it is listed, or else
// one of the rule's, at the series' own time of day - which is where it is drawn,
// except on a day the clocks skip that time.
function storedStartOf(occurrence, recur) {
    let drawn = toLocalInputValue(occurrence.start, occurrence.allDay);
    if ((recur.rdates || []).indexOf(drawn) >= 0) return drawn;
    return drawn.slice(0, 10) + String(recur.dtstart).slice(10);
}

// Whether a stored value is one of the rule's own dates, from the series' start, within its
// end and exclusions aside. An added date that is one of them is the same occurrence (RFC
// 5545 counts it once), and goes with the rule.
function isRuleDate(recur, value) {
    if (!recur.freq) return false;
    let allDay = String(recur.dtstart).length === 10;
    let at = toFakeUtc(allDay ? new Date(String(value).slice(0, 10) + 'T00:00') : new Date(value));
    return new rrule.RRule(ruleOptions(recur, allDay)).between(at, at, true).length > 0;
}

// Where the rule a split goes on with ends: as set in the dialog if that was changed
// there, else as the series' own. A count set in the dialog counts from the cut, not from
// the series' start, so only an until bounds it.
function endGoingOn(recur, was, endEdited) {
    if (!endEdited) return { end: was.end, until: was.until, count: was.count };
    return recur.end === 'until' ? { end: 'until', until: recur.until, count: null }
        : { end: 'never', until: null, count: null };
}

// The rule's next date drawn after a stored start: the pattern as edited (the series'
// own, parts the form can't show included, where the edit left it alone), from the
// series' own start, less its exclusions and within the end it goes on with, in the new
// part's form. A rule that had no time of day takes the moved occurrence's.
function nextRuleDateAfter(recur, occurrence, allDay, cut, moved, end) {
    let was = occurrence.extendedProps.recur;
    let pattern = recur.source && recur.source === was.source ? was : recur;
    let rule = Object.assign({}, pattern, end, { dtstart: was.dtstart });
    let at = function (s) { return toFakeUtc(occurrence.allDay ? new Date(s + 'T00:00') : new Date(s)); };
    let set = new rrule.RRuleSet();
    set.rrule(new rrule.RRule(ruleOptions(rule, occurrence.allDay)));
    (was.exdates || []).forEach(function (s) { set.exdate(at(s)); });
    let next = set.after(at(cut), false);
    if (!next) return null;
    // The count left, as the dialog showed it or the user typed it, is of the rule's dates from the cut
    // on; those between the cut and the new start, excluded ones too (RFC 5545 3.3.10), are left behind.
    if (recur.end === 'count' && recur.count) {
        let skipped = countOccurrencesBefore(rule, occurrence.allDay, fromFakeUtc(next))
            - countOccurrencesBefore(rule, occurrence.allDay, occurrence.start);
        recur.count = Math.max(1, recur.count - skipped);
    }
    let found = toLocalInputValue(fromFakeUtc(next), occurrence.allDay);
    if (allDay) return found.slice(0, 10);
    return occurrence.allDay ? found + String(moved).slice(10) : found;
}

// "This and following": the series from the occurrence the change started at takes
// the excluded and added dates after it; the earlier ones stay with the series it is
// cut from. From one of the rule's dates, the new part starts where that occurrence
// went, and the rule falls at its time of day, so an exclusion of one of the rule's
// dates moves as far as the rule's time did. From an added date that isn't also one of
// the rule's, the rule goes on as it was, from its next date drawn after the cut, and
// the moved occurrence is listed before that start. That departs from RFC 5545, which
// has DTSTART as the first instance (3.8.5.2), so a client holding to it may not show
// that one date; this app draws every listed date. With no date of the rule's left, the
// new part is a list of dates. An added date moves as far as the moved occurrence did,
// one that is also a rule date as the rule does; one excluded as well is no occurrence
// and goes nowhere. The moved occurrence is one of its own, and no exclusion takes it
// out. A list of dates lists its start too, or a file with neither RRULE nor RDATE
// reads back as a plain event.
function takeListedDatesFrom(occurrence, recur, allDay, endEdited) {
    let was = occurrence.extendedProps.recur;
    let cut = storedStartOf(occurrence, was);
    // a list of dates is its start and the dates it lists alike, and its start may come after some of them
    let added = (was.rdates || []).concat(!was.freq && (was.rdates || []).indexOf(was.dtstart) < 0 ? [was.dtstart] : []);
    let moved = recur.dtstart;
    let end = endGoingOn(recur, was, endEdited);
    // a list of dates given a rule here has no rule to go on with: the new one starts where the occurrence went.
    // An added date the rule reaches once its end is moved is one of its dates, and the new part starts there too
    let fromAdded = !!recur.freq && !!was.freq && added.indexOf(cut) >= 0
        && !isRuleDate(Object.assign({}, was, end), cut);
    if (fromAdded) {
        let next = nextRuleDateAfter(recur, occurrence, allDay, cut, moved, end);
        if (next) recur.dtstart = next;
        else {
            // a list of dates, with nothing of the rule's text left to keep
            Object.assign(recur, { freq: null, interval: 1, end: 'never', until: null, count: null });
            delete recur.source;
            delete recur.sourceFields;
        }
    }
    // An added date goes as far as the moved occurrence did. From one of the rule's dates that is how far the
    // rule's time of day went, as the rule's dates go; from an added date the rule stays where it was, and the
    // dialog may have taken the occurrence to another day, which the dates listed after it go to as well.
    let ownMove = storedMinutes(moved) - storedMinutes(cut)
        + (fromAdded ? 1440 * daysBetweenInputDates(String(cut).slice(0, 10), String(moved).slice(0, 10)) : 0);
    let ruleMove = storedMinutes(recur.dtstart) - storedMinutes(was.dtstart);
    let after = function (list) { return (list || []).filter(function (s) { return s > cut; }); };
    // An added date that is excluded too is no occurrence (RFC 5545), so neither goes along: moved as
    // an added date, the exclusion could land on one of the rule's. At the series' time it takes out
    // one of the rule's dates as well, and stays as an exclusion of that.
    let excluded = was.exdates || [];
    let seriesTime = storedMinutes(was.dtstart);
    let rdates = after(added).filter(function (s) { return excluded.indexOf(s) < 0; });
    let exdates = after(was.exdates).filter(function (s) {
        return added.indexOf(s) < 0 || storedMinutes(s) === seriesTime;
    });
    let shift = function (s) {
        return shiftStored(s, rdates.indexOf(s) >= 0 && !isRuleDate(was, s) ? ownMove : ruleMove, allDay);
    };
    let movedAdded = rdates.map(shift);
    // an exclusion of one of the rule's dates, moved with the rule, can land on the new start, the moved
    // occurrence or an added date, which are occurrences of their own and stay
    let lands = exdates.map(function (s) {
        let d = shift(s);
        return d === recur.dtstart || d === moved || movedAdded.indexOf(d) >= 0;
    });
    exdates = exdates.filter(function (s, i) { return !lands[i]; });
    recur.exdates = recur.freq ? exdates.map(shift) : [];
    recur.rdates = movedAdded;
    keepAddedDays(recur, { exdates: exdates, rdates: rdates, dtstart: was.dtstart }, allDay);
    if (fromAdded || !recur.freq) {
        // turned all-day, an exclusion of the rule's date that day would take the moved occurrence out with it
        recur.exdates = recur.exdates.filter(function (d) { return d !== moved; });
        recur.rdates.unshift(moved);
    }
}

// Identifies a stored event to the host: which file, in which calendar
// folder. Matches the fields its download/email/share handlers read.
function hostEventRef(ev) {
    let placement = eventPlacements[ev.id] || placementOf(ev);
    return {
        calendarName: placement.calendarName,
        id: ev.id,
        year: placement.year,
        month: placement.month,
        isRecurring: placement.isRecurring
    };
}

function persistDelete(eventId, placement) {
    if (!placement) return;
    deletedSinceLoad[eventId] = true;
    scheduleReminders();
    hostSend({
        type: 'delete',
        calendarName: placement.calendarName,
        year: placement.year,
        month: placement.month,
        Id: eventId,
        isRecurring: placement.isRecurring
    });
    delete eventPlacements[eventId];
}

// The `save` payload for one event. Import batches these into a single
// message instead of sending one write per event - see importParsed.
function eventSavePayload(ev, placement) {
    placement = placement || placementOf(ev);
    return {
        calendarName: placement.calendarName,
        year: placement.year,
        month: placement.month,
        Id: ev.id,
        name: ev.title,
        item: buildIcsDocument(eventToIcsLines(ev)),
        isRecurring: placement.isRecurring
    };
}

function taskSavePayload(task) {
    return {
        isTask: true,
        calendarName: task.calendarId,
        Id: task.id,
        name: task.title,
        item: buildIcsDocument(taskToIcsLines(task))
    };
}

// The previous app kept a changed occurrence inside its series' file. Here it
// is an entry of its own, but nothing is written until something is saved or
// deleted - and either one rewrites or removes that file, taking every other
// occurrence in it along. So they are all written out first, and the series
// with them. Returns true if `id` was one of those occurrences: it has no file
// of its own yet, so there is nothing to delete.
function migrateOverridesOf(id) {
    let separator = id.indexOf(OVERRIDE_ID_SEPARATOR);
    let seriesId = separator === -1 ? id : id.slice(0, separator);
    let pending = unmigratedOverrides[seriesId];
    // Dropped first, so anything re-entering here can't recurse.
    if (!pending) return false;
    delete unmigratedOverrides[seriesId];
    pending.forEach(function (overrideId) {
        if (overrideId === id) return;
        let override = calendar.getEventById(overrideId);
        if (override) persistEvent(override);
    });
    if (seriesId === id) return false;
    let series = calendar.getEventById(seriesId);
    if (series) persistEvent(series);
    return pending.indexOf(id) !== -1;
}

function persistEvent(ev, partOf) {
    if (!ev || !isEntryWritable(ev)) return;
    if (isGuestSession) {
        persistLinkedEvent(ev);
        return;
    }
    if (isSharedEntry(ev)) {
        // Written where it lives, which is the owner's own file. The host takes the
        // snapshot from what actually landed there rather than from what was sent.
        if (refusedAsAMove(ev)) return;
        hostSend({ type: 'saveShared', owner: ev.extendedProps.sharedOwner,
            uid: ev.extendedProps.sharedUid, calendarName: ev.extendedProps.calendarId,
            item: buildIcsDocument(eventToIcsLines(ev)) });
        return;
    }
    scheduleReminders();
    migrateOverridesOf(ev.id);
    let placement = placementOf(ev);
    let previous = eventPlacements[ev.id];
    let moved = !!previous && !samePlacement(previous, placement);
    // The new file first and the stale one after. Paths always differ here (that is what
    // "moved" means), so the order is free of races either way - but an entry that was
    // shared has to exist at its new place before the old one goes, or whoever it was
    // shared with is left holding nothing in between. The host does that on `movedFrom`.
    let payload = eventSavePayload(ev, placement);
    if (moved) payload.movedFrom = previous;
    // an occurrence taken out of that series
    if (partOf) payload.partOf = partOf;
    hostSend(Object.assign({ type: 'save' }, payload));
    if (moved) persistDelete(ev.id, previous);
    eventPlacements[ev.id] = placement;
}

// Adds an event locally and writes it back in one step - every create path
// in this app goes through here so none can silently skip persistence.
function addAndPersist(payload, partOf) {
    let ev = calendar.addEvent(payload);
    if (ev) persistEvent(ev, partOf);
    return ev;
}

// An entry reached through a capability on one file - a link, or something shared with us -
// lives where its owner keeps it, and where that is encodes its date. Nothing here can move
// it there, so an edit that would is refused rather than leaving them an entry their own
// calendar looks for in the wrong month. Which calendar it is filed under is not compared:
// that is ours to decide, and the form hands back a name where a link has none at all.
function refusedAsAMove(ev) {
    let arrived = eventPlacements[ev.id];
    let now = placementOf(ev);
    if (!arrived || sameFolder(arrived, now)) {
        return false;
    }
    showToast('This entry can be changed, but not moved to another month');
    return true;
}

function persistLinkedEvent(ev) {
    if (refusedAsAMove(ev)) return;
    hostSend({ type: 'saveLinked', item: buildIcsDocument(eventToIcsLines(ev)) });
}

function removeAndPersist(ev) {
    if (isSharedEntry(ev)) {
        // Only ever our own snapshot: the entry belongs to whoever shared it, and this is
        // us saying we no longer want to follow it.
        hostSend({ type: 'deleteShared', owner: ev.extendedProps.sharedOwner,
            uid: ev.extendedProps.sharedUid, calendarName: ev.extendedProps.calendarId });
        removeFromGrid(ev);
        return;
    }
    let placement = eventPlacements[ev.id] || placementOf(ev);
    removeFromGrid(ev);
    if (!migrateOverridesOf(ev.id)) persistDelete(ev.id, placement);
}

function calendarFromHost(entry, index) {
    let color = entry.color || DEFAULT_CALENDAR_COLOR;
    let sharedWithUs = entry.owner != null && entry.owner !== hostUsername;
    // The host resolves this against the stored directory itself, because only
    // the filesystem knows what a share actually granted. An older host that
    // says nothing means what the app used to assume: ours is writable, a
    // shared one is not.
    let writable = entry.writable != null ? entry.writable : !sharedWithUs;
    return {
        id: entry.name,
        name: entry.name,
        color: color,
        visible: true,
        primary: index === 0 && !sharedWithUs,
        readOnly: isGuestSession || !writable,
        owner: entry.owner
    };
}

// Renaming, sharing and colour are the owner's to decide; a write grant only
// covers the entries inside the calendar.
function isOwnCalendar(cal) {
    return !cal || cal.owner == null || cal.owner === hostUsername;
}

// A guest or read-only session can't write anything, so the create paths
// are removed outright instead of failing silently inside persistEvent.
function applyReadOnlyMode() {
    // Opening a single shared .ics gives a session with no calendar of its
    // own, where "New" would open a form that could not save anything.
    let canCreate = !isGuestSession && defaultCalendarId() != null;
    toolbarAddButton.style.display = canCreate ? '' : 'none';
    // Importing is creating. Without this the entries land on the grid, the
    // write is skipped, and the summary still claims they were imported.
    overflowImportButton.style.display = canCreate ? '' : 'none';
    addCalendarButton.style.display = isGuestSession ? 'none' : '';
    // A link is one file, with no calendar of our own to copy an entry into. What can be
    // done to the entry itself is decided per entry when the popover opens.
    popoverDuplicateButton.style.display = isGuestSession ? 'none' : '';
}

function applyHostCalendars(hostCalendars) {
    calendars = (hostCalendars || []).map(calendarFromHost);
    applyReadOnlyMode();
    renderCalendarList();
    // an open form keeps the calendar picked in it, while it is there, and one untouched still is
    let untouched = formState(modalBackdrop) === formOpenedWith;
    let picked = calendarSelectInput.value;
    renderCalendarSelectOptions(calendars.some(function (cal) { return cal.id === picked; }) ? picked : null);
    if (untouched) formOpenedWith = formState(modalBackdrop);
}

// Both host buckets arrive as one .ics document per entry, and a file that
// won't parse is skipped rather than failing the whole load with it.
function forEachParsedEntry(entries, handle) {
    (entries || []).forEach(function (entry) {
        let parsed;
        try {
            parsed = parseIcsFile(entry.data);
        } catch (e) {
            return;
        }
        handle(parsed, entry);
    });
}

// One .ics per task, exactly as events are stored - the file's own UID is
// the id, so a task written by another client keeps its identity here.
function addHostTasksFrom(entries) {
    forEachParsedEntry(entries, function (parsed, entry) {
        parsed.tasks.forEach(function (task) {
            if (getTaskById(task.id) || deletedSinceLoad[task.id]) return;
            task.calendarId = entry.calendarName;
            tasks.push(task);
            taskCalendars[task.id] = entry.calendarName;
        });
    });
}

// A legacy event file can hold a master plus its RECURRENCE-ID overrides,
// so a single entry can yield more than one event.
function addHostEventsFrom(entries) {
    // One render for the whole batch: a month can carry hundreds of events and
    // adding them one at a time re-renders the grid for each.
    calendar.batchRendering(function () {
        forEachParsedEntry(entries, function (parsed, entry) {
            parsed.events.forEach(function (payload) {
                if (calendar.getEventById(payload.id) || deletedSinceLoad[payload.id]) return;
                payload.extendedProps.calendarId = entry.calendarName;
                payload.color = colorForCalendarId(entry.calendarName);
                // Hidden or shown from the start, so the pass over the whole grid that follows
                // a bucket finds nothing of this bucket's to change.
                payload.display = isCalendarVisible(entry.calendarName) ? 'auto' : 'none';
                let ev = calendar.addEvent(payload);
                if (!ev) return;
                eventPlacements[ev.id] = placementOf(ev);
                let separator = ev.id.indexOf(OVERRIDE_ID_SEPARATOR);
                // alone in its file, there is nothing beside it that a save would take along
                if (separator === -1 || parsed.events.length === 1) return;
                let seriesId = ev.id.slice(0, separator);
                if (!unmigratedOverrides[seriesId]) unmigratedOverrides[seriesId] = [];
                unmigratedOverrides[seriesId].push(ev.id);
            });
        });
    });
}

// A load arrives as a shell - who we are, which calendars there are, which
// month is on screen - followed by one message per bucket of stored entries
// (each month around the one on screen, the recurring folder, the tasks) as
// the host finishes reading it. The grid is up and usable from the shell;
// `pendingLoadBuckets` is only what is still outstanding.
let pendingLoadBuckets = 0;
let pendingLoadImport = null;
// Deleted while this load's buckets were still arriving. A bucket read
// before the delete reached the store still carries the entry, and without
// this it would come back as a ghost the store no longer has.
let deletedSinceLoad = Object.create(null);

// A bar that arrives and leaves inside half a second reads as a flicker rather than as
// progress, and a calendar with few entries loads in about that. It waits to see whether
// the read is slow enough to be worth saying so, and once up it stays long enough to be
// read. One timer for both directions, so a new load cancels a pending hide and the other
// way round.
let loadProgressTimer = null;
let loadProgressShownAt = 0;

function showLoadProgress(show) {
    const waiting = loadProgressTimer != null;
    if (show) {
        if (! loadProgressEl.hidden) {
            // up already: call off a hide that was waiting out its minimum
            clearTimeout(loadProgressTimer);
            loadProgressTimer = null;
            return;
        }
        // A show already on its way is left to run. Restarting the wait on every bucket
        // that arrives would hold the bar back for the whole of a long load - the one
        // load it is there for.
        if (waiting) return;
        loadProgressTimer = setTimeout(() => {
            loadProgressTimer = null;
            loadProgressShownAt = Date.now();
            loadProgressEl.hidden = false;
        }, 300);
        return;
    }
    clearTimeout(loadProgressTimer);
    loadProgressTimer = null;
    if (loadProgressEl.hidden) return;
    const shown = Date.now() - loadProgressShownAt;
    if (shown >= 400) {
        loadProgressEl.hidden = true;
        return;
    }
    loadProgressTimer = setTimeout(() => {
        loadProgressTimer = null;
        loadProgressEl.hidden = true;
    }, 400 - shown);
}

function setPendingLoadBuckets(count) {
    pendingLoadBuckets = count > 0 ? count : 0;
    // The state, kept apart from the bar's own coming and going: whether a read is
    // outstanding is exact, while the bar waits before showing and lingers once shown.
    // The attribute only exists from the first load onwards, so "0" means loaded.
    loadProgressEl.dataset.pending = pendingLoadBuckets;
    showLoadProgress(pendingLoadBuckets > 0);
    if (pendingLoadBuckets > 0) return;
    requestAnimationFrame(placeAgenda);
    let opened = pendingLoadImport;
    pendingLoadImport = null;
    if (opened) importFiles([{ name: opened.name, read: function () { return Promise.resolve(opened.text); } }]);
}

// Only the messages this load asked for count down; a month the grid asked
// for on its own carries no flag.
function noteLoadBucket(data) {
    if (data.loadBucket === true && pendingLoadBuckets > 0)
        setPendingLoadBuckets(pendingLoadBuckets - 1);
}

function handleHostLoad(data) {
    deletedSinceLoad = Object.create(null);
    applyHostTheme(data.currentTheme);
    hostUsername = data.username;
    isGuestSession = data.isReadOnly != null ? data.isReadOnly : (data.username == null);
    applyReadOnlyMode();
    applyHostCalendars(data.calendars);
    calendar.getEvents().forEach(function (ev) { ev.remove(); });
    eventPlacements = Object.create(null);
    loadedYearMonths = Object.create(null);
    unmigratedOverrides = Object.create(null);
    // The host cancels its walks as it sends this, so nothing swept for the
    // calendars being replaced can still be on its way. The buckets still in
    // flight for a previous load are dropped by the host for the same reason.
    resetSweepState();
    tasks = [];
    taskCalendars = Object.create(null);
    // The three months the host reads for this load: marked here so the grid
    // does not ask for them again while they are on their way.
    if (typeof data.yearMonth === 'number') {
        loadedYearMonths[data.yearMonth - 1] = true;
        loadedYearMonths[data.yearMonth] = true;
        loadedYearMonths[data.yearMonth + 1] = true;
    }
    // Year shows more than those three, and the view on screen asked for its
    // months before the host was there to hear, or before this load forgot them.
    requestMonthsIfMissing(calendar.view.activeStart, calendar.view.activeEnd);
    syncAllTaskEvents();
    renderTaskList();
    applyCalendarVisibility();
    // The host raises a spinner before the iframe exists and leaves it to
    // us to say when the first paint is done - it never clears it itself.
    hostSend({ type: 'removeSpinner' });
    // An .ics the user opened from their Peergos files rides along with this
    // load rather than arriving as its own importICSFile message - the host
    // only sends that one for a guest session. It waits for the buckets:
    // importing first would take a second copy of every event this calendar
    // already holds, since none of them are here to be recognised yet.
    let importParams = data.importCalendarEventParams;
    pendingLoadImport = importParams && importParams.contents
        ? { name: importParams.filename || 'calendar.ics', text: importParams.contents }
        : null;
    setPendingLoadBuckets(data.pendingBuckets || 0);
}

function handleHostLoadAdditional(data) {
    addHostEventsFrom(data.currentMonth);
    scheduleReminders();
    // Recurring entries belong to no month and arrive without one.
    if (typeof data.yearMonth === 'number') loadedYearMonths[data.yearMonth] = true;
    applyCalendarVisibility();
    resolvePendingSearchJump();
    noteLoadBucket(data);
    requestAnimationFrame(placeAgenda);
    // No removeSpinner: the host raises none for a month fetch, and these
    // replies arrive in any order (a year view asks for twelve at once), so
    // clearing here would lift a spinner raised by a save or a share.
}

// --- entries someone else owns ------------------------------------------------------
// The host keeps a snapshot of the owner's file beside a pointer back to it. This draws
// the snapshot: it is on the grid whether the owner's data can be reached or not, and the
// host says afterwards whether it is up to date, writable, or out of reach.
//
// The id carries the owner as well as the entry's own UID. Two people can share entries
// carrying the same one, and an older import of our own can be holding it already.
let SHARED_ID_PREFIX = 'shared:';

function sharedIdFor(owner, uid) {
    return SHARED_ID_PREFIX + owner + ':' + uid;
}

function sharedPointerFromLines(lines) {
    let read = function (name) { return icsPropertyValue(lines, 'X-PEERGOS-SRC-' + name); };
    let owner = read('OWNER'), uid = read('UID');
    if (!owner || !uid) return null;
    return {owner: owner, uid: uid, detached: read('DETACHED') === 'true'};
}

function addSharedEntries(entries) {
    forEachParsedEntry(entries, function (parsed, entry) {
        parsed.events.forEach(function (payload) {
            let extra = payload.extendedProps || {};
            let pointer = sharedPointerFromLines(extra.sourceLines);
            if (pointer == null) return;
            let id = sharedIdFor(pointer.owner, pointer.uid);
            let already = calendar.getEventById(id);
            if (already) already.remove();
            payload.id = id;
            payload.editable = false;
            payload.extendedProps = Object.assign({}, extra, {
                calendarId: entry.calendarName,
                sharedOwner: pointer.owner,
                sharedUid: pointer.uid,
                // Until the host has reached the owner's file, a shared entry is something
                // to read. It says so itself rather than borrowing the answer from the
                // calendar it is filed under, which is one of ours and writable.
                sharedWritable: false,
                sharedDetached: pointer.detached
            });
            let added = calendar.addEvent(payload);
            // Where it arrived, so an edit that would move it can be told apart from one
            // that would not. Nothing else uses a shared entry's placement: its file is the
            // owner's, and this app never writes it.
            if (added) eventPlacements[id] = placementOf(added);
        });
    });
}

function handleHostLoadShared(data) {
    addSharedEntries(data.shared);
    applyCalendarVisibility();
    noteLoadBucket(data);
}

// One snapshot, after the host has followed its pointer: brought up to date, found
// writable, or out of reach. A snapshot is never taken away here - offline and revoked
// look the same from a capability on one file.
function handleSharedReconciled(data) {
    if (data.data) {
        addSharedEntries([{calendarName: data.calendarName, data: data.data}]);
    }
    let ev = calendar.getEventById(sharedIdFor(data.owner, data.uid));
    if (!ev) return;
    ev.setExtendedProp('sharedWritable', data.writable === true);
    ev.setExtendedProp('sharedDetached', data.detached === true);
    applyCalendarVisibility();
}

function isSharedEntry(ev) {
    return !!(ev && ev.extendedProps && ev.extendedProps.sharedOwner);
}

// Only our own is ours to pass on - a single entry somebody shared and one sitting in a
// whole calendar of theirs alike. The host refuses to resolve anything else.
function isOursToShare(ev) {
    return !!ev && !isGuestSession && !isSharedEntry(ev)
        && isOwnCalendar(getCalendarById(ev.extendedProps.calendarId));
}

// What decides whether an entry can be changed: a shared one answers for itself, anything
// else takes the answer from the calendar it is in.
function isEntryWritable(ev) {
    if (!ev) return false;
    if (isSharedEntry(ev)) {
        return ev.extendedProps.sharedWritable === true && ev.extendedProps.sharedDetached !== true;
    }
    return isCalendarWritable(ev.extendedProps.calendarId);
}

function handleHostLoadTasks(data) {
    addHostTasksFrom(data.tasks);
    syncAllTaskEvents();
    renderTaskList();
    scheduleReminders();
    noteLoadBucket(data);
}

// Non-recurring events are stored per month, so a month that has never been
// fetched has to be asked for before its events can show up.
// Another device, a CalDAV client or the phone's own calendar can write into
// the same store while this is open; nothing tells us when. This asks the host
// to read it all again - the same path as a fresh open, so the grid, the task
// list and the sweep index all start from what is actually stored now.
function requestRefresh() {
    // a scrolled Agenda comes back at the day it shows, as a refresh empties it first; one not
    // touched since it opened is placed as it was
    let list = calendar.view.type === 'listWeek' && !agendaPlace && scrollerOf(calendarEl.querySelector('[role="listitem"]'));
    if (list) {
        let top = list.getBoundingClientRect().top + 1;
        let days = Array.from(list.querySelectorAll('[role="listitem"] > [data-date]'));
        let shown = days.filter(function (el) { return el.parentElement.getBoundingClientRect().top <= top; }).pop() || days[0];
        // at the very top, where a pull starts, it stays there, above a day the refresh may add
        if (shown) agendaPlace = list.scrollTop ? shown.dataset.date : 'start';
    }
    // The grid's date is local: read as UTC, the first of a month east of
    // Greenwich is still the previous month, and the host would load around that.
    let date = calendar.getDate();
    hostSend({ type: 'refresh', year: date.getFullYear(), month: date.getMonth() + 1 });
}

function requestMonthsIfMissing(start, end) {
    let cursor = new Date(Date.UTC(start.getUTCFullYear(), start.getUTCMonth(), 1));
    while (cursor < end) {
        requestMonthIfMissing(cursor);
        cursor = new Date(Date.UTC(cursor.getUTCFullYear(), cursor.getUTCMonth() + 1, 1));
    }
}

function requestMonthIfMissing(date) {
    let yearMonth = date.getUTCFullYear() * 12 + date.getUTCMonth();
    if (loadedYearMonths[yearMonth]) return;
    loadedYearMonths[yearMonth] = 'asked';
    hostSend({ type: 'loadAdditional', year: date.getUTCFullYear(), month: date.getUTCMonth() + 1 });
}

// One shape in both directions: `type` names the message and the rest is its
// payload. Built without a prototype, so a message naming "constructor" finds
// nothing to call.
let hostHandlers = Object.assign(Object.create(null), {
    ping: function (data) {
        applyHostTheme(data.currentTheme);
        hostHasEmailApp = data.hasEmail === true;
        hostSend({ type: 'pong' });
    },
    setTheme: function (data) { applyHostTheme(data.currentTheme); },
    load: handleHostLoad,
    // a save the user took back, as the entry had been changed elsewhere
    refresh: requestRefresh,
    loadAdditional: handleHostLoadAdditional,
    loadTasks: handleHostLoadTasks,
    loadShared: handleHostLoadShared,
    sharedReconciled: handleSharedReconciled,
    sweepBatch: handleSweepBatch,
    sweepDone: handleSweepDone,
    // A secret link to a single .ics arrives this way and never sends a
    // `load`: there are no calendars behind it, so nothing here can be saved
    // and the session is read-only whatever else it looks like.
    importICSFile: function (data) {
        if (data.loadCalendarAsGuest) {
            isGuestSession = true;
            linkWritable = !!data.writable;
            applyReadOnlyMode();
        }
        let added = importIcsText(data.contents);
        // The host raises the spinner and only the frame takes it down, which a
        // normal load does from its load shell. A link with no account behind it
        // never gets one, so it says so here.
        hostSend({ type: 'removeSpinner' });
        // And a link opened with no account behind it was sent to show one entry, so it
        // is opened rather than left to be found on a month nobody asked for. A frame later,
        // as that is when a time grid just drawn scrolls to its morning.
        if (isGuestSession && added.length > 0)
            requestAnimationFrame(function () { setTimeout(openLinkedEntry, 0, added[0]); });
    },
    respondAddCalendar: handleCalendarAdded,
    calendarIds: handleCalendarIds,
    savedAll: handleSavedAll,
    respondRenameCalendar: function (data) { respondToCalendarRename(data.calendar); },
    respondCalendarColorChange: function (data) {
        respondToCalendarColorChange(data.calendarName, data.newColor);
    },
    respondDeleteCalendar: function (data) { respondToCalendarDelete(data.calendar); },
    showEntry: function (data) {
        if (typeof data.id !== 'string' || typeof data.at !== 'number' || !isFinite(data.at)) return;
        showRequestedEntry(data.id, new Date(data.at));
    }
});

// Said as soon as there is something here to listen, and in every document this frame
// loads, not only the first. The host sends the calendars once, on the strength of a
// handshake that a document before this one may have answered, and postMessage keeps
// nothing for a listener that registers later - so a frame that arrives after that went
// out is never told anything, and shows an empty grid for ever. This is how it asks.
(function () {
    let parentDomain = window.location.host.substring(window.location.host.indexOf('.') + 1);
    window.parent.postMessage({ type: 'hello' }, window.location.protocol + '//' + parentDomain);
})();

window.addEventListener('message', function (e) {
    // The parent page is this iframe's host minus the leading `calendar.`
    // label; anything else is not the host and is ignored outright.
    let parentDomain = window.location.host.substring(window.location.host.indexOf('.') + 1);
    if (e.origin !== window.location.protocol + '//' + parentDomain) return;
    if (e.source !== window.parent) return;
    if (e.data == null || typeof e.data !== 'object') return;
    hostWindow = e.source;
    hostOrigin = e.origin;
    let handler = hostHandlers[e.data.type];
    if (handler != null) handler(e.data);
});

function applyHostTheme(theme) {
    if (theme == null) return;
    isDarkMode = theme === 'dark-mode';
    if (isDarkMode) document.documentElement.setAttribute('data-color-scheme', 'dark');
    else document.documentElement.removeAttribute('data-color-scheme');
    calendars.forEach(function (cal) { applyCalendarColor(cal.id); });
    renderCalendarList();
}

// --- Calendar CRUD, delegated to the host ---
// The host owns the name prompt (its validation and uniqueness rules) and
// the directory it creates on disk, so the local list is only updated once
// it answers back.

// A new calendar starts on a random colour, which the picker then opens at.
// Random hue only: saturation and brightness stay in a band that reads on
// both themes, where a flat random RGB would hand out near-white and mud.
// A hue close to a calendar that already exists is re-rolled a few times, so
// "random" does not mean "another blue next to the blue one".
function randomCalendarColor() {
    let taken = calendars.map(function (c) { return rgbToHsv(hexToRgb(c.color) || hexToRgb(DEFAULT_CALENDAR_COLOR)).h; });
    let hue = 0;
    for (let attempt = 0; attempt < 8; attempt++) {
        hue = Math.random() * 360;
        let clash = taken.some(function (h) {
            let gap = Math.abs(h - hue);
            return Math.min(gap, 360 - gap) < 25;
        });
        if (!clash) break;
    }
    return hexFromRgb(hsvToRgb({ h: hue, s: 0.55 + Math.random() * 0.2, v: 0.65 + Math.random() * 0.2 }));
}

function requestAddCalendar(name, color) {
    hostSend({ type: 'requestAddCalendar', newName: name, newColor: color || randomCalendarColor() });
}

// The host renames in place and echoes the *same* object back with only
// `name` updated, so `id` rides along untouched as the only record of
// which calendar this was.
function requestRenameCalendar(cal, newName) {
    hostSend({ type: 'requestRenameCalendar', newName: newName, calendar: { id: cal.id, name: cal.name, color: cal.color, owner: cal.owner } });
}

function requestCalendarColorChange(cal, color) {
    hostSend({ type: 'requestCalendarColorChange', calendarName: cal.name, newColor: color });
}

function respondToCalendarAdd(newName, newColor) {
    if (!newName || getCalendarById(newName)) return;
    calendars.push({ id: newName, name: newName, color: newColor || randomCalendarColor(), visible: true });
    applyReadOnlyMode();
    renderCalendarList();
    renderCalendarSelectOptions();
}

// Renaming changes the calendar's identity on the wire, so every event
// pointing at the old name has to be repointed - and their stored
// placements with them, or the next save would write to the old folder.
function respondToCalendarRename(renamed) {
    if (!renamed || !renamed.id || !renamed.name || renamed.id === renamed.name) return;
    let cal = getCalendarById(renamed.id);
    if (!cal) return;
    let previousName = cal.id;
    cal.id = renamed.name;
    cal.name = renamed.name;
    calendar.getEvents().forEach(function (ev) {
        if (ev.extendedProps.calendarId !== previousName) return;
        ev.setExtendedProp('calendarId', renamed.name);
        let placement = eventPlacements[ev.id];
        if (placement) placement.calendarName = renamed.name;
    });
    // Tasks address their calendar by name too. Left behind they would point
    // at a calendar that no longer exists, and the next save would resolve to
    // nothing and be refused.
    tasks.forEach(function (task) {
        if (task.calendarId !== previousName) return;
        task.calendarId = renamed.name;
        if (taskCalendars[task.id] === previousName) taskCalendars[task.id] = renamed.name;
    });
    searchIndex.forEach(function (rec) {
        if (rec.extendedProps.calendarId === previousName) rec.extendedProps.calendarId = renamed.name;
    });
    renderCalendarList();
    renderCalendarSelectOptions();
    renderTaskList();
}

function respondToCalendarColorChange(calendarName, newColor) {
    let cal = getCalendarById(calendarName);
    if (!cal) return;
    cal.color = newColor;
    applyCalendarColor(cal.id);
    renderCalendarList();
    // The panel's dots take their colour from the calendar as well, and the
    // grid copies of tasks are events so applyCalendarColor already has them.
    renderTaskList();
}

function respondToCalendarDelete(deleted) {
    let name = deleted && (deleted.calendarName || deleted.name);
    if (!name) return;
    tasks.filter(function (t) { return t.calendarId === name; })
        .forEach(function (t) { delete taskCalendars[t.id]; });
    tasks = tasks.filter(function (t) { return t.calendarId !== name; });
    renderTaskList();
    calendar.getEvents().forEach(function (ev) {
        if (ev.extendedProps.calendarId === name) {
            delete eventPlacements[ev.id];
            ev.remove();
        }
    });
    searchIndex = searchIndex.filter(function (rec) { return rec.extendedProps.calendarId !== name; });
    calendars = calendars.filter(function (c) { return c.id !== name; });
    // Losing the last calendar we could write to takes "New" with it.
    applyReadOnlyMode();
    renderCalendarList();
    renderCalendarSelectOptions();
}

// Registered here rather than in index.html so a failure can be reported
// to the host, which shows the "allow third-party cookies" hint - without
// it this subdomain iframe has no offline cache.
navigator.serviceWorker.getRegistration('./').then(function (registration) {
    return registration || navigator.serviceWorker.register('sw.js', { scope: './' });
}).catch(function () {
    let parentDomain = window.location.host.substring(window.location.host.indexOf('.') + 1);
    window.parent.postMessage('sw-registration-failure', window.location.protocol + '//' + parentDomain);
});
