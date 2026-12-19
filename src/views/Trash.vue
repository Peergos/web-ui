<template>
<article class="app-view pg-view trash-view">
	<AppHeader>
		<template #primary>
			<h1>{{ translate("APPNAV.TRASH") }}</h1>
		</template>
	</AppHeader>
	<main>
		<Spinner v-if="showSpinner"></Spinner>
		<Confirm
			v-if="showConfirm"
			v-on:hide-confirm="hideConfirm()"
			:confirm_message="confirm_message"
			:confirm_body="confirm_body"
			:consumer_func="confirm_func"
			:consumer_cancel_func="() => {}">
		</Confirm>
		<div class="trash-bar">
			<label class="trash-bar__days" for="trash-days">
				<span>{{ translate("TRASH.DAYS") }}</span>
				<select id="trash-days" class="pg-input" v-model="days" @change="saveDays()" :disabled="!loaded">
					<option v-for="d in dayChoices" :key="d" :value="d">{{ translate("TRASH.DAYS.N").replace("$N", d) }}</option>
				</select>
			</label>
			<button id="empty-trash" type="button" class="pg-btn pg-btn--danger" :disabled="entries.length == 0" @click="confirmEmpty()">
				{{ translate("TRASH.EMPTY") }}
			</button>
		</div>
		<div class="trash-list">
			<div class="table-responsive">
				<table class="trash-table pg-table">
					<thead>
					<tr>
						<th class="trash-table__glyph"/>
						<th class="trash-table__name">{{ translate("DRIVE.NAME") }}</th>
						<th class="trash-table__path">{{ translate("TRASH.FROM") }}</th>
						<th class="trash-table__date">{{ translate("TRASH.DELETED") }}</th>
						<th class="trash-table__size">{{ translate("DRIVE.SIZE") }}</th>
						<th class="trash-table__action"/>
					</tr>
					</thead>
					<tbody>
					<tr v-for="entry in entries" :key="entry.id">
						<td class="trash-table__glyph">
							<AppIcon class="card__icon" :icon="fileIcon(entry.file.getFileProperties().getType())"/>
						</td>
						<td class="trash-table__name" :id="'trash-name-' + entry.id" :title="entry.name">{{ entry.name }}</td>
						<td class="trash-table__path" :title="entry.folder">{{ entry.folder }}</td>
						<td class="trash-table__date">{{ entry.deleted != null ? formatDeleted(entry.deleted) : "" }}</td>
						<td class="trash-table__size">{{ entry.size != null ? convertBytesToHumanReadable(entry.size) : "" }}</td>
						<!-- each button is named with the item, as "Restore report.pdf" -->
						<td class="trash-table__action">
							<button type="button" class="pg-btn pg-btn--onTone trash-table__restore" :id="'trash-restore-' + entry.id"
								:aria-labelledby="'trash-restore-' + entry.id + ' trash-name-' + entry.id" @click="restore(entry)">{{ translate("TRASH.RESTORE") }}</button>
							<button type="button" class="pg-btn pg-btn--danger trash-table__delete" :id="'trash-delete-' + entry.id"
								:aria-labelledby="'trash-delete-' + entry.id + ' trash-name-' + entry.id" @click="confirmDelete(entry)">{{ translate("TRASH.DELETE") }}</button>
						</td>
					</tr>
					</tbody>
				</table>
			</div>
			<section v-if="loaded && entries.length == 0" class="pg-empty">
				<span class="pg-empty__mark" aria-hidden="true">
					<svg viewBox="0 0 32 32" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><use href="#trash"/></svg>
				</span>
				<h2>{{ translate("TRASH.EMPTY.TITLE") }}</h2>
				<p>{{ translate("TRASH.EMPTY.BODY").replace("$N", days) }}</p>
			</section>
		</div>
	</main>
</article>
</template>

<script>
const AppHeader = require("../components/AppHeader.vue");
const AppIcon = require("../components/AppIcon.vue");
const Confirm = require("../components/confirm/Confirm.vue");
const Spinner = require("../components/spinner/Spinner.vue");
const i18n = require("../i18n/index.js");
const fileIcon = require("../mixins/fileicon/index.js");
const mixins = require("../mixins/mixins.js");
const trash = require("../mixins/trash/index.js");
module.exports = {
	components: {
		AppHeader,
		AppIcon,
		Confirm,
		Spinner,
	},
	data: function() {
		return {
			showSpinner: false,
			loaded: false,
			trash: null,
			entries: [],
			days: null,
			// what the setting is, while the select shows one not yet saved
			savedDays: null,
			showConfirm: false,
			confirm_message: "",
			confirm_body: "",
			confirm_func: () => {},
		};
	},
	mixins: [i18n, fileIcon, mixins, trash],
	computed: {
		...Vuex.mapState([
			'context',
		]),
		// the choices, and a setting made some other way
		dayChoices() {
			let choices = this.TRASH_DAY_CHOICES;
			return choices.includes(this.savedDays) ? choices : choices.concat([this.savedDays]).sort((a, b) => a - b);
		},
	},
	created: function() {
		this.days = this.savedDays = this.TRASH_DEFAULT_DAYS;
		this.load();
	},
	methods: {
		load: async function() {
			this.showSpinner = true;
			try {
				let listing;
				try {
					listing = await this.purgeTrash();
				} catch (t) {
					// what can't be cleared out now is still listed, so it can be restored; if the list fails too,
					// that is the one error shown
					listing = await this.listTrash();
					this.trashFailed(t);
				}
				this.trash = listing.trash;
				this.entries = listing.entries;
				this.loaded = true;
				// a folder's size fills in once it is counted, without holding up the list
				this.refreshTrashBytes(Promise.resolve({entries: this.entries}));
				if (this.trash != null)
					this.days = this.savedDays = await this.getTrashDays(this.trash);
			} catch (t) {
				this.trashFailed(t);
			} finally {
				this.showSpinner = false;
			}
		},
		// as Drive's table shows a date, in local time
		formatDeleted: function(d) {
			let two = n => (n < 10 ? "0" : "") + n;
			return d.getFullYear() + "-" + (d.getMonth() + 1) + "-" + d.getDate()
				+ " " + two(d.getHours()) + ":" + two(d.getMinutes()) + ":" + two(d.getSeconds());
		},
		// what is done changes the listing, which is read again rather than patched
		act: async function(fn) {
			if (this.showSpinner)
				return;
			this.showSpinner = true;
			try {
				await fn();
			} catch (t) {
				this.trashFailed(t);
			}
			this.showSpinner = false;
			await this.load();
			this.$store.dispatch("updateUsage");
		},
		// A shorter time deletes at once what is older than it, so that is asked first
		saveDays: function() {
			// one made while the list is being read again isn't saved, so it doesn't stay shown
			if (this.showSpinner) {
				this.days = this.savedDays;
				return;
			}
			let days = this.days;
			let save = () => this.act(() => this.setTrashDays(days));
			// an item whose record wasn't read for the list may be older than it
			let unsure = days < this.savedDays && this.entries.some(e => e.unread);
			if (! unsure && this.expiredIn(this.entries, days).length == 0)
				return save();
			this.confirm_message = this.translate("TRASH.DAYS.CONFIRM").replace("$N", days);
			this.confirm_body = this.translate("TRASH.FOR.GOOD");
			this.confirm_func = save;
			this.showConfirm = true;
		},
		// a setting not saved goes back to the saved one, which a Yes then replaces
		hideConfirm: function() {
			this.showConfirm = false;
			this.days = this.savedDays;
		},
		// once an item has left the list, the keyboard carries on from the row that took its place
		focusRow: function(index) {
			this.$nextTick(() => {
				let buttons = this.$el.querySelectorAll(".trash-table__restore");
				let next = buttons[Math.min(index, buttons.length - 1)] || this.$el.querySelector("#trash-days");
				if (next != null)
					next.focus();
			});
		},
		restore: async function(entry) {
			let index = this.entries.indexOf(entry);
			await this.act(async () => this.toastRestored(await this.restoreFromTrash(this.trash, entry)));
			this.focusRow(index);
		},
		confirmDelete: function(entry) {
			this.confirm_message = this.translate("TRASH.DELETE.CONFIRM").replace("$NAME", () => entry.name);
			this.confirm_body = this.translate("TRASH.FOR.GOOD");
			let index = this.entries.indexOf(entry);
			this.confirm_func = () => this.act(() => this.deleteFromTrash(this.trash, [entry], [])).then(() => this.focusRow(index));
			this.showConfirm = true;
		},
		confirmEmpty: function() {
			this.confirm_message = this.translate("TRASH.EMPTY.CONFIRM");
			this.confirm_body = this.translate("TRASH.FOR.GOOD");
			this.confirm_func = () => this.act(async () => {
				let listing = await this.listTrash();
				await this.deleteFromTrash(listing.trash, listing.entries, listing.orphans);
			});
			this.showConfirm = true;
		},
	},
};
</script>

<style>
/* the drive's own list, as the shared view has it: across the whole window, on .pg-table */
.trash-view main {
	max-width: none;
	padding: 0;
	gap: 0;
}

.trash-bar {
	display: flex;
	flex-wrap: wrap;
	align-items: center;
	justify-content: space-between;
	gap: 8px 16px;
	padding: 8px 32px;
}

.trash-bar__days {
	display: flex;
	flex-wrap: wrap;
	align-items: center;
	gap: 8px;
	margin: 0;
	color: var(--pg-muted);
	font-size: 14px;
	font-weight: normal;
}

/* the app's global select rule sets a 300px minimum and a margin */
.trash-bar__days select {
	width: auto;
	min-width: 0;
	margin: 0;
}

.trash-list {
	display: flex;
	flex-direction: column;
	min-width: 0;
}

.trash-list .table-responsive {
	border: 0;
}

/* centred, and clear of the edges of a phone */
.trash-list .pg-empty {
	width: calc(100% - 24px);
}

.trash-table th:last-child,
.trash-table td:last-child {
	padding-right: 32px;
}

.trash-table th.trash-table__glyph,
.trash-table td.trash-table__glyph {
	width: 52px;
	padding: 0 8px 0 32px;
}

.trash-table td.trash-table__glyph .card__icon {
	display: block;
	width: 26px;
	height: 26px;
	color: var(--pg-muted);
}

.trash-table tbody tr {
	height: 48px;
}

.trash-table td {
	color: var(--pg-muted);
	font-size: 13px;
	white-space: nowrap;
}

/* a long name or folder is cut short rather than pushing the buttons out of the window */
.trash-table td.trash-table__name {
	font-size: 15px;
	color: var(--color);
	width: 45%;
	max-width: 0;
	overflow: hidden;
	text-overflow: ellipsis;
}

.trash-table td.trash-table__path {
	width: 30%;
	max-width: 0;
	overflow: hidden;
	text-overflow: ellipsis;
}

.trash-table .trash-table__date {
	width: 200px;
	font-variant-numeric: tabular-nums;
}

.trash-table .trash-table__size {
	width: 100px;
	font-variant-numeric: tabular-nums;
}

.trash-table td.trash-table__action {
	text-align: right;
}

.trash-table .trash-table__action .pg-btn {
	min-height: 32px;
	padding: 6px 14px;
	font-size: 13px;
}

.trash-table .trash-table__restore {
	color: var(--pg-on-ok);
}

.trash-table .trash-table__restore:hover {
	color: var(--pg-on-ok);
	background-color: var(--pg-tint-ok);
}

/* ---------- phone ---------- */

@media (max-width: 1024px) {
	.trash-bar {
		padding: 8px 12px;
	}

	.trash-table thead {
		display: none;
	}

	.trash-table tbody tr {
		display: grid;
		grid-template-columns: 34px minmax(0, 1fr) auto;
		grid-template-areas:
			"glyph name act"
			"glyph path act"
			"glyph when act";
		align-items: center;
		column-gap: 8px;
		row-gap: 2px;
		height: auto;
		padding: 10px 12px;
	}

	.trash-table td,
	.trash-table tbody td:first-child,
	.trash-table tbody td:last-child {
		padding: 0;
		max-width: none;
		width: auto;
	}

	/* as specific as the desktop rules they undo */
	.trash-table td.trash-table__name,
	.trash-table td.trash-table__path,
	.trash-table td.trash-table__date {
		width: auto;
		max-width: none;
	}

	.trash-table td.trash-table__glyph { grid-area: glyph; }
	.trash-table td.trash-table__name { grid-area: name; overflow: hidden; text-overflow: ellipsis; }
	.trash-table td.trash-table__path { grid-area: path; overflow: hidden; text-overflow: ellipsis; }
	.trash-table td.trash-table__date { grid-area: when; white-space: normal; }
	.trash-table td.trash-table__size { display: none; }

	.trash-table td.trash-table__action {
		grid-area: act;
		display: flex;
		flex-direction: column;
		gap: 4px;
	}

	.trash-table .trash-table__action .pg-btn {
		min-height: 44px;
		padding: 6px 16px;
	}
}
</style>
