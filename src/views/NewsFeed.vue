<template>
<article class="app-view pg-view newsfeed-view">
	<AppHeader>
		<template #primary>
			<h1>{{ translate("NEWSFEED.TITLE") }}</h1>
		</template>

	</AppHeader>

	<!-- the account bar carries the view's name and the account, nothing else: what the
	     view itself offers goes in a bar of its own under it, as the drive's does -->
	<div class="newsfeed-bar">
            <button type="button" :disabled="showSpinner" class="pg-btn pg-btn--quiet" @click="refresh()" aria-label="Refresh">
                <i v-if="showSpinner" aria-hidden="true">
                    <svg class="refresh-icon imageRotate" viewBox="0 0 1792 1792" xmlns="http://www.w3.org/2000/svg"><path d="M1639 1056q0 5-1 7-64 268-268 434.5t-478 166.5q-146 0-282.5-55t-243.5-157l-129 129q-19 19-45 19t-45-19-19-45v-448q0-26 19-45t45-19h448q26 0 45 19t19 45-19 45l-137 137q71 66 161 102t187 36q134 0 250-65t186-179q11-17 53-117 8-23 30-23h192q13 0 22.5 9.5t9.5 22.5zm25-800v448q0 26-19 45t-45 19h-448q-26 0-45-19t-19-45 19-45l138-138q-148-137-349-137-134 0-250 65t-186 179q-11 17-53 117-8 23-30 23h-199q-13 0-22.5-9.5t-9.5-22.5v-7q65-268 270-434.5t480-166.5q146 0 284 55.5t245 156.5l130-129q19-19 45-19t45 19 19 45z" fill="currentColor"/></svg>
                </i>
                <i v-if="!showSpinner" aria-hidden="true" >
                    <svg class="refresh-icon" viewBox="0 0 1792 1792" xmlns="http://www.w3.org/2000/svg"><path d="M1639 1056q0 5-1 7-64 268-268 434.5t-478 166.5q-146 0-282.5-55t-243.5-157l-129 129q-19 19-45 19t-45-19-19-45v-448q0-26 19-45t45-19h448q26 0 45 19t19 45-19 45l-137 137q71 66 161 102t187 36q134 0 250-65t186-179q11-17 53-117 8-23 30-23h192q13 0 22.5 9.5t9.5 22.5zm25-800v448q0 26-19 45t-45 19h-448q-26 0-45-19t-19-45 19-45l138-138q-148-137-349-137-134 0-250 65t-186 179q-11 17-53 117-8 23-30 23h-199q-13 0-22.5-9.5t-9.5-22.5v-7q65-268 270-434.5t480-166.5q146 0 284 55.5t245 156.5l130-129q19-19 45-19t45 19 19 45z" fill="currentColor"/></svg>
                </i>
            </button>
		<button type="button" class="pg-btn pg-btn--primary" @click="addNewPost()">
			{{ translate("NEWSFEED.NEW") }}
		</button>
	</div>

        <section v-if="buildingFeed" class="pg-empty">
            <span class="pg-empty__mark" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M7 9h10M7 13h10M7 17h6"/></svg>
            </span>
            <h2>{{ translate("NEWSFEED.BUILDING") }}</h2>
            <p>{{ translate("NEWSFEED.MINUTE") }}</p>
        </section>
    <main v-else class="newsfeed__container">
            <Spinner v-if="showSpinner"></Spinner>
            <div @click="closeMenus($event)" class="newsfeed__column">
                <AppInstall
                    v-if="showAppInstallation"
                    v-on:hide-app-installation="closeAppInstallation"
                    :appInstallSuccessFunc="appInstallSuccess"
                    :appPropsFile="appInstallPropsFile"
                    :installFolder="appInstallFolder"
                    :templateInstanceAppName="templateInstanceAppName"
                    :templateInstanceTitle="templateInstanceTitle"
                    :templateAppIconBase64="templateAppIconBase64"
                    :templateInstanceChatId="templateInstanceChatId">
                </AppInstall>
                <SocialPost
                    v-if="showSocialPostForm"
                    :closeSocialPostForm="closeSocialPostForm"
                    :socialFeed="socialFeed"
                    :showMessage="showMessage"
                    :socialPostAction="socialPostAction"
                    :currentSocialPostEntry="currentSocialPostEntry">
                </SocialPost>
                <Gallery
                    v-if="showEmbeddedGallery"
                    v-on:hide-gallery="showEmbeddedGallery = false"
                    :files="filesToViewInGallery"
                    :hideGalleryTitle="true"
                    :context="context">
                </Gallery>
                <ViewProfile
                    v-if="showProfileViewForm"
                    v-on:hide-profile-view="showProfileViewForm = false"
                    :profile="profile">
                </ViewProfile>
                <Confirm
                    v-if="showConfirm"
                    v-on:hide-confirm="showConfirm = false"
                    :confirm_message='confirm_message'
                    :confirm_body="confirm_body"
                    :consumer_cancel_func="confirm_consumer_cancel_func"
                    :consumer_func="confirm_consumer_func">
                </Confirm>
                <AppSandbox
                    v-if="showAppSandbox"
                    v-on:hide-app-sandbox="closeAppSandbox"
                    :sandboxAppName="sandboxAppName"
                    :sandboxAppChatId="sandboxAppChatId"
                    :currentFile="currentFile"
                    :currentPath="currentPath"
                    :htmlAnchor="htmlAnchor"
                >
                </AppSandbox>
                <FolderPicker
                    v-if="showFolderPicker"
                    :baseFolder="folderPickerBaseFolder" :selectedFolder_func="selectedFoldersFromPicker"
                    :multipleFolderSelection="false"
                    :initiallySelectedPaths="[]"
                    :pickerTitle="folderPickerTitle">
                </FolderPicker>
                <ul id="appMenu" v-if="showAppMenu" class="pg-menu" tabindex="0" @focusout="$event.currentTarget.contains($event.relatedTarget) || closeMenus(null)" @keydown.esc="closeMenus(null)" v-bind:style="{top:menutop, left:menuleft}" style="display:block;min-width:100px;">
                    <li id='open-in-app' v-for="app in availableApps" tabindex="0" v-on:keyup.enter="appOpen($event, app.name, app.path, app.file)" v-on:click="appOpen($event, app.name, app.path, app.file)">{{app.contextMenuText}}</li>
                </ul>
                <div id="scroll-area">
                    <section v-if="data.length==0" class="pg-empty">
                        <span class="pg-empty__mark" aria-hidden="true">
                            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="4" width="18" height="16" rx="2"/><path d="M7 9h10M7 13h10M7 17h6"/></svg>
                        </span>
                        <h2>{{ translate("NEWSFEED.BUILT") }}</h2>
                        <p>{{ translate("NEWSFEED.DESC") }}</p>
                    </section>
                    <ul id="editMenu" v-if="showEditMenu" class="pg-menu" tabindex="0" @focusout="$event.currentTarget.contains($event.relatedTarget) || closeMenus(null)" @keydown.esc="closeMenus(null)" v-bind:style="{top:menutop, left:menuleft}" style="display:block;min-width:100px;">
                        <li tabindex="0" @keyup.enter="editPost($event, currentRow)" @click="editPost($event, currentRow)">{{ translate("DRIVE.EDIT") }}</li>
                        <li tabindex="0" @keyup.enter="deletePost(currentRow)" @click="deletePost(currentRow)">{{ translate("DRIVE.DELETE") }}</li>
                    </ul>
                    <ul id="friendMenu" v-if="showFriendMenu" class="pg-menu" tabindex="0" @focusout="$event.currentTarget.contains($event.relatedTarget) || closeMenus(null)" @keydown.esc="closeMenus(null)" v-bind:style="{top:menutop, left:menuleft}" style="display:block;min-width:100px;">
                        <li v-if="introductions[currentRow.link] != null" class="feed-introduce" tabindex="0" @keyup.enter="requestViaIntroduction(currentRow)" @click="requestViaIntroduction(currentRow)">
                            {{ translate("NEWSFEED.INTRODUCED").replace("$OWNER", currentRow.sharer).replace("$SHARER", introductions[currentRow.link].via) }}</li>
                        <li v-else tabindex="0" @keyup.enter="sendFriendRequest(currentRow)" @click="sendFriendRequest(currentRow)">{{ translate("NEWSFEED.FRIEND") }}</li>
                    </ul>

                    <div id="feed" class="feed">
                        <div v-for="entry in blocks" class="feed__entry">
                            <p v-if="entry[0].isLastEntry" class="pg-note feed__end">{{ translate("NEWSFEED.END") }}</p>
                            <div v-if="!entry[0].isLastEntry" class="feed-card">
                            <div v-if="displaySharingItem(entry)" class="feed-share">
                                <div class="feed-meta feed-meta--wrap">
                                    <a v-if="entry[0].sharer != context.username && canLoadProfile(entry[0].sharer)" v-on:click="displayProfile(entry[0].sharer)" class="feed-avatar-link">
                                        <img v-if="entry[0].sharerThumbnail.length > 0" v-bind:src="entry[0].sharerThumbnail" class="profile-thumbnail" alt="">
                                        <span v-if="entry[0].sharerThumbnail.length == 0" class="feed-avatar" aria-hidden="true">{{ initialOf(entry[0].sharer) }}</span>
                                        <span class="feed-author">{{ entry[0].sharer }}</span>
                                    </a>
                                    <a v-if="entry[0].sharer == context.username" v-on:click="displayProfile(entry[0].sharer)" class="feed-avatar-link">
                                        <img v-if="entry[0].sharerThumbnail.length > 0" v-bind:src="entry[0].sharerThumbnail" class="profile-thumbnail" alt="">
                                        <span v-if="entry[0].sharerThumbnail.length == 0" class="feed-avatar" aria-hidden="true">{{ initialOf(entry[0].sharer) }}</span>
                                    </a>
                                    <span v-if="entry[0].sharer != context.username && !canLoadProfile(entry[0].sharer)" class="feed-author">{{ entry[0].sharer }}</span>
                                    <span class="feed-info">{{ entry[0].info }}</span>
                                    <a v-if="entry[0].displayFilename" v-on:click="viewFolder(entry[0])" class="feed-link">
                                        <span class="feed-link__name" :title="entry[0].link">{{ entry[0].name }}</span>
                                    </a>
                                    <button v-if="introductions[entry[0].link] != null" type="button" class="pg-btn feed-introduce"
                                        @click="requestViaIntroduction(entry[0])">
                                        {{ translate("NEWSFEED.INTRODUCED").replace("$OWNER", entry[0].owner).replace("$SHARER", entry[0].sharer) }}
                                    </button>
                                </div>
                                <div v-if="!entry[0].isPost && !entry[0].isMedia" class="feed-preview">
                                    <FeedTile v-if="entry[0].tile != null" :key="entry[0].link" :entry="entry[0]" :tileApp="entry[0].tile" :budget="tileBudget" @open="openTile">
                                        <a class="feed-preview__icon">
                                            <AppIcon @click.stop="openTile(entry[0])" class="card__icon" :icon="fileIcon(entry[0].fileType)"></AppIcon>
                                        </a>
                                    </FeedTile>
                                    <a v-if="entry[0].tile == null && !entry[0].hasThumbnail && !entry[0].isChat" class="feed-preview__icon">
                                        <AppIcon @click.stop="view($event, entry[0])" class="card__icon" :icon="fileIcon(entry[0].fileType)"></AppIcon>
                                    </a>
                                    <span v-if="entry[0].tile == null && entry[0].hasThumbnail && !entry[0].isChat" class="feed-preview__frame">
                                        <img v-on:click="view($event, entry[0])" v-bind:src="entry[0].thumbnail" class="feed-preview__thumb" alt=""/>
                                        <MediaMark :type="entry[0].fileType" class="feed-mark"/>
                                    </span>
                                    <button v-if="entry[0].isChat && entry[0].isNewChat" type="button" class="pg-btn pg-btn--primary" @click="joinConversation(entry[0])">{{ translate("NEWSFEED.JOIN") }}</button>
                                    <button v-if="entry[0].isChat && !entry[0].isNewChat" type="button" class="pg-btn" @click="openConversation(entry[0])">{{ translate("DRIVE.VIEW") }}</button>
                                </div>
                                <div v-if="!entry[0].isDirectory && entry[0].sharer != context.username && !entry[0].isMedia && canComment(entry[0])" class="feed-actions">
                                    <button type="button" class="pg-btn pg-btn--quiet feed-action" @click="addComment($event, entry[0])">
                                        <svg class="inline-svg" viewBox="0 0 1792 1792" xmlns="http://www.w3.org/2000/svg" aria-hidden="true"><path d="M896 384q-204 0-381.5 69.5t-282 187.5-104.5 255q0 112 71.5 213.5t201.5 175.5l87 50-27 96q-24 91-70 172 152-63 275-171l43-38 57 6q69 8 130 8 204 0 381.5-69.5t282-187.5 104.5-255-104.5-255-282-187.5-381.5-69.5zm896 512q0 174-120 321.5t-326 233-450 85.5q-70 0-145-8-198 175-460 242-49 14-114 22h-5q-15 0-27-10.5t-16-27.5v-1q-3-4-.5-12t2-10 4.5-9.5l6-9 7-8.5 8-9q7-8 31-34.5t34.5-38 31-39.5 32.5-51 27-59 26-76q-157-89-247.5-220t-90.5-281q0-174 120-321.5t326-233 450-85.5 450 85.5 326 233 120 321.5z"/></svg>
                                        Comment
                                    </button>
                                </div>
                            </div>
                            <div v-if="hasThread(entry)" class="feed-thread">
                                    <div v-for="(row, rowIndex) in entry">
                                        <div v-if="displayMedia(entry, rowIndex, row)">
                                            <div class="feed-media" v-bind:style="{ marginLeft: threadIndent(row) }">
                                                <div v-for="(media, mediaIndex) in row.mediaList" class="feed-media__item">
                                                    <a v-if="!media.hasThumbnail">
                                                        <AppIcon v-on:click="viewMediaList(row.mediaList, mediaIndex)" class="card__icon" :icon="fileIcon(media.fileType)"> </AppIcon>
                                                    </a>
                                                    <img v-if="media.hasThumbnail" v-on:click="viewMediaList(row.mediaList, mediaIndex)" v-bind:src="media.thumbnail" alt=""/>
                                                    <MediaMark v-if="media.hasThumbnail" :type="media.fileType" class="feed-mark"/>
                                                </div>
                                            </div>
                                            <div v-if="displayCommentButtonForPrevious(entry, rowIndex)" class="feed-actions" v-bind:style="{ marginLeft: threadIndent(entry[rowIndex-1]) }">
                                                <button type="button" class="pg-btn pg-btn--quiet feed-action" @click="addComment($event, entry[rowIndex-1]) && rowIndex == 1">
                                                    <svg class="inline-svg" viewBox="0 0 1792 1792" xmlns="http://www.w3.org/2000/svg" aria-hidden="true"><path d="M1792 1120q0 166-127 451-3 7-10.5 24t-13.5 30-13 22q-12 17-28 17-15 0-23.5-10t-8.5-25q0-9 2.5-26.5t2.5-23.5q5-68 5-123 0-101-17.5-181t-48.5-138.5-80-101-105.5-69.5-133-42.5-154-21.5-175.5-6h-224v256q0 26-19 45t-45 19-45-19l-512-512q-19-19-19-45t19-45l512-512q19-19 45-19t45 19 19 45v256h224q713 0 875 403 53 134 53 333z"/></svg>
                                                    Reply
                                                </button>
                                            </div>
                                        </div>
                                        <div v-if="displayPost(entry, rowIndex, row) && isHidden(row)" class="feed-post feed-post--hidden" :class="{'feed-post--reply': row.indent > 1}" v-bind:style="{ marginLeft: threadIndent(row) }">
                                            <div class="post-content pg-note">{{ translate("NEWSFEED.HIDDEN.BLOCKED") }}</div>
                                        </div>
                                        <div v-if="displayPost(entry, rowIndex, row) && !isHidden(row)" class="feed-post" :class="{'feed-post--reply': row.indent > 1}" v-bind:style="{ marginLeft: threadIndent(row) }">
                                                <div class="feed-meta">
                                                    <a v-if="row.sharer != context.username && canLoadProfile(row.sharer)" v-on:click="displayProfile(row.sharer)" class="feed-avatar-link">
                                                        <img v-if="row.sharerThumbnail.length > 0" v-bind:src="row.sharerThumbnail" class="profile-thumbnail" alt="">
                                                        <span v-if="row.sharerThumbnail.length == 0" class="feed-avatar" aria-hidden="true">{{ initialOf(row.sharer) }}</span>
                                                    </a>
                                                    <a v-if="row.sharer == context.username" v-on:click="displayProfile(row.sharer)" class="feed-avatar-link">
                                                        <img v-if="row.sharerThumbnail.length > 0" v-bind:src="row.sharerThumbnail" class="profile-thumbnail" alt="">
                                                        <span v-if="row.sharerThumbnail.length == 0" class="feed-avatar" aria-hidden="true">{{ initialOf(row.sharer) }}</span>
                                                    </a>
                                                    <span class="feed-meta__text">
                                                    <span v-if="row.sharer != context.username && canLoadProfile(row.sharer)" class="feed-author">
                                                        {{ row.sharer }}
                                                    </span>
                                                    <a
                                                        v-if="row.sharer!= context.username && !canLoadProfile(row.sharer)"
                                                        v-on:click="displayFriendMenu($event, row)"
                                                        class="feed-author feed-link">
                                                        <span>{{ row.sharer }}&nbsp;</span>
                                                    </a>
                                                    <span class="feed-info">{{ row.info }}</span>
                                                    <span class="feed-status">{{ row.status}}</span>
                                                    </span>
                                                    <button v-if="row.sharer == context.username" type="button" class="feed-post__more" aria-label="Edit or delete" @click="displayEditMenu($event, row)">
                                                        <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><circle cx="5" cy="12" r="1.8"/><circle cx="12" cy="12" r="1.8"/><circle cx="19" cy="12" r="1.8"/></svg>
                                                    </button>
                                                </div>
                                                <div class="post-content" v-if="row.name.length > 0">{{ row.name }}</div>
                                            <div v-if="!(rowIndex + 1 < entry.length && entry[rowIndex+1].isMedia) && displayCommentButton(entry, row)" class="feed-actions">
                                                <button type="button" class="pg-btn pg-btn--quiet feed-action" @click="addComment($event, row)">
                                                    <svg class="inline-svg" viewBox="0 0 1792 1792" xmlns="http://www.w3.org/2000/svg" aria-hidden="true"><path d="M1792 1120q0 166-127 451-3 7-10.5 24t-13.5 30-13 22q-12 17-28 17-15 0-23.5-10t-8.5-25q0-9 2.5-26.5t2.5-23.5q5-68 5-123 0-101-17.5-181t-48.5-138.5-80-101-105.5-69.5-133-42.5-154-21.5-175.5-6h-224v256q0 26-19 45t-45 19-45-19l-512-512q-19-19-19-45t19-45l512-512q19-19 45-19t45 19 19 45v256h224q713 0 875 403 53 134 53 333z"/></svg>
                                                    Reply
                                                </button>
                                            </div>
                                        </div>
                                    </div>
                            </div>
                            </div>
                        </div>
                    </div>
                    <div v-if="hasLoadedInitialResults && !noMoreResults" class="feed__more">
                        <button :disabled="requestingMoreResults" type="button" class="pg-btn" v-on:click="requestMoreResults()">{{ translate("NEWSFEED.MORE") }}</button>
                    </div>
                </div>
            </div>
        </main>
	</article>
</template>

<script>

const AppButton = require("../components/AppButton.vue");
const AppHeader = require("../components/AppHeader.vue");
const AppIcon = require("../components/AppIcon.vue");
const AppInstall = require("../components/sandbox/AppInstall.vue");
const Confirm = require("../components/confirm/Confirm.vue");
const SocialPost = require("../components/social/SocialPost.vue");
const FeedTile = require("../components/social/FeedTile.vue");
const TileBudget = require("../components/social/tile-budget.js");
const FolderPicker = require('../components/picker/FolderPicker.vue');
const Gallery = require("../components/drive/DriveGallery.vue");
const MediaMark = require("../components/drive/MediaMark.vue");
const ViewProfile = require("../components/profile/ViewProfile.vue");
const AppSandbox = require("../components/sandbox/AppSandbox.vue");
const Spinner = require("../components/spinner/Spinner.vue");
const i18n = require("../i18n/index.js");
const fileIcon = require("../mixins/fileicon/index.js");

const routerMixins = require("../mixins/router/index.js");
const mixins = require("../mixins/mixins.js");
const errors = require("../mixins/errors/index.js");
const UriDecoder = require("../mixins/uridecoder/index.js");

const UriDecoder = require("../mixins/uridecoder/index.js");

module.exports = {
    components: {
		SocialPost,
		FeedTile,
		FolderPicker,
		Gallery,
		MediaMark,
		ViewProfile,
		AppButton,
		AppSandbox,
		AppHeader,
		AppIcon,
		AppInstall,
		Confirm,
		Spinner,
    },
    data: function() {
        return {
            buildingFeed: true,
            showSpinner: false,
            data: [],
            pageEndIndex : 0,
            pageSize: 40,
            requestingMoreResults: false,
            noMoreResults: false,
            showProfileViewForm:false,
            profile: {
                firstName: "",
                lastName: "",
                biography: "",
                primaryPhone: "",
                primaryEmail: "",
                profileImage: "",
                status: "",
                webRoot: ""
            },
            showSocialPostForm: false,
            socialPostAction: '',
            currentSocialPostEntry: null,
            showEmbeddedGallery: false,
            filesToViewInGallery: [],
            showEditMenu: false,
            showFriendMenu: false,
            showAppMenu: false,
            menutop:"",
            menuleft:"",
            currentRow: {},
            showConfirm: false,
            confirm_message: "",
            confirm_body: "",
            confirm_consumer_cancel_func: () => {},
            confirm_consumer_func: () => {},
            hasLoadedInitialResults: false,
            socialFeed: null,
            seenPosts: new Map(),
            knownChats: [],
            messenger: null,
            sharedItemsProcessedMap: new Map(),
            // the introduction each reshared item of a stranger's came with, by its path
            introductions: {},
            entryTree: null,
            showAppSandbox: false,
            sandboxAppName: '',
            sandboxAppChatId: '',
            showAppInstallation: false,
            appInstallPropsFile: null,
            appInstallFolder: '',
            appInstalledEntry: null,
            availableApps: [],
            sharerThumbnailCache: new Map(),
            currentFile: null,
            currentPath: null,
            currentProps: null,
            htmlAnchor: "",
            templateInstanceAppName: "",
            templateInstanceTitle: "",
            templateAppIconBase64: "",
            templateInstanceChatId: "",
            showFolderPicker: false,
            folderPickerBaseFolder: "",
            multipleFolderSelection: false,
            initiallySelectedPaths: [],
            folderPickerTitle: "Select App install folder",
            // Frozen so Vue leaves it unproxied: tiles hand it plain objects to compare.
            tileBudget: Object.freeze(TileBudget(6)),
        }
    },
    props: [],
	mixins:[routerMixins, mixins, i18n, fileIcon, errors, UriDecoder],
  	created: function() {
        let that = this;
        this.entryTree = new this.Tree(this);
        this.retryOnConflict(() => this.context.getSocialFeed()).thenApply(function(socialFeed) {
                that.socialFeed = socialFeed;
                that.messenger = new peergos.shared.messaging.Messenger(that.context);
                that.showSpinner = true;
                that.pageEndIndex = that.socialFeed.getLastSeenIndex();
                let startIndex = Math.max(0, that.pageEndIndex - that.pageSize);
                that.retrieveResults(startIndex, that.pageEndIndex, []).thenApply(function(additionalItems) {
                    that.buildingFeed = false;
                        that.pageEndIndex = startIndex;
                        let items = that.filterSharedItems(additionalItems.reverse());
                        let numberOfEntries = items.length;
                        if (numberOfEntries == 0 && startIndex > 0) {
                            that.requestMoreResults();
                        } else {
                            that.buildTimeline(items).thenApply(function(timelineEntries) {
                                that.data = timelineEntries;
                                that.showSpinner = false;
                                that.hasLoadedInitialResults = true;
                                Vue.nextTick(function() {
                                    that.refresh();
                                });
                            });
                        }
                }).exceptionally(function(throwable) {
                    that.showMessage(throwable.getMessage());
                    that.showSpinner = false;
                });
            }).exceptionally(function(throwable) {
                that.showMessage(throwable.getMessage());
                that.showSpinner = false;
            });
    },
	mounted(){
	},
    methods: {
        displayCommentButton: function(entry, row) {
            if (this.displaySharingItem(entry)) {
                return row.sharer != this.context.username && this.canComment(row);
            } else {
                return this.canComment(row);
            }
        },
        displayPost: function(entry, rowIndex, row) {
            if (this.displaySharingItem(entry)) {
                return rowIndex >= 1 && row.isPost;
            } else {
                return row.isPost;
            }
        },
        displayCommentButtonForPrevious: function(entry, rowIndex) {
            if (this.displaySharingItem(entry)) {
                return entry[rowIndex-1].sharer != this.context.username && this.canComment(entry[rowIndex-1]);
            } else {
                return this.canComment(entry[rowIndex-1]);
            }
        },
        displayMedia: function(entry, rowIndex, row) {
            if (this.isHidden(row)) {
                return false;
            }
            if (this.displaySharingItem(entry)) {
                return rowIndex >= 2 && row.isMedia;
            } else {
                return row.isMedia;
            }
        },
        // whether an entry has posts or media to show under it: a share on its own has neither
        hasThread: function(entry) {
            return entry.some((row, rowIndex) => this.displayPost(entry, rowIndex, row) || this.displayMedia(entry, rowIndex, row));
        },
        displaySharingItem: function(entry) {
            return !entry[0].isPost && !entry[0].isMedia;
        },
        updateSocialFeedInstance: function(updated) {
            // TODO put this in vuex store
            this.socialFeed = updated;
        },
        displayProfile: function(username){
            this.showSpinner = true;
            let that = this;
            let context = this.context;
            peergos.shared.user.ProfilePaths.getProfile(username, context).thenApply(profile => {
                var base64Image = "";
                if (profile.profilePhoto.isPresent()) {
                    var str = "";
                    let data = profile.profilePhoto.get();
                    for (let i = 0; i < data.length; i++) {
                        str = str + String.fromCharCode(data[i] & 0xff);
                    }
                    if (data.byteLength > 0) {
                        base64Image = "data:image/png;base64," + window.btoa(str);
                    }
                }
                that.profile = {
                    firstName: profile.firstName.isPresent() ? profile.firstName.get() : "",
                    lastName: profile.lastName.isPresent() ? profile.lastName.get() : "",
                    biography: profile.bio.isPresent() ? profile.bio.get() : "",
                    primaryPhone: profile.phone.isPresent() ? profile.phone.get() : "",
                    primaryEmail: profile.email.isPresent() ? profile.email.get() : "",
                    profileImage: base64Image,
                    status: profile.status.isPresent() ? profile.status.get() : "",
                    webRoot: profile.webRoot.isPresent() ? profile.webRoot.get() : ""
                };
                that.showSpinner = false;
                that.showProfileViewForm = true;
            }).exceptionally(function(throwable) {
                console.log('unable to get profile for user:' + username);
            });
        },
        addNewPost: function() {
            this.showSocialPostForm = false;
            let that = this;
            Vue.nextTick(function() {
                that.currentSocialPostEntry = null;
                that.socialPostAction = 'add';
                that.showSocialPostForm = true;
            });
        },
        closeSocialPostForm: function(action, newPath, newSocialPost, newFile, originalPath) {
            if (newPath != null && !newPath.startsWith("/")) {
                newPath = "/" + newPath;
            }
            // an edit can end after its composer was closed, with another one open by then
            if (action != 'edit' || this.currentSocialPostEntry === newFile) {
                this.showSocialPostForm = false;
                this.currentSocialPostEntry = null;
            }
            let that = this;
            if (action == 'edit') {
                var index = this.data.findIndex(v => v.link === originalPath);
                if (index != -1) { //could have been deleted
		            // assume only 1 text item in body for now
                    this.data[index].name = newSocialPost.body.toArray([])[0].inlineText();
                    this.data[index].socialPost = newSocialPost;
                    this.data[index].status = newSocialPost.previousVersions.toArray([]).length > 0 ? "[" + this.translate("NEWSFEED.EDITED") + "]" : "";
                }
            } else {
                if (newSocialPost != null) {
                    this.refresh();
                }
            }
        },
        /** Where a menu opens: by the pointer, or under the control for a key press, which has
         *  none. In the window's own coordinates, as the menus are fixed there, and kept inside
         *  it, so on a phone a menu cannot open off the side of the screen. */
        menuPosition: function(event, dx, dy) {
            let x = event.clientX, y = event.clientY;
            if (! x && ! y && event.currentTarget && event.currentTarget.getBoundingClientRect) {
                let from = event.currentTarget.getBoundingClientRect();
                x = from.right;
                y = from.bottom;
            }
            const menuWidth = 200;
            return {left: Math.max(8, Math.min(x + dx, window.innerWidth - menuWidth - 8)), top: y + dy};
        },
	// a menu closes as the drive's does: once focus leaves it, which a tap or a click anywhere
	// else does, whether in the feed or around it, or on escape
	focusMenu: function(id) {
	    this.$nextTick(() => {
	        let menu = document.getElementById(id);
	        if (menu)
	            menu.focus();
	    });
	},
	closeMenus: function(e) {
	    this.showEditMenu = false;
        this.showFriendMenu = false;
        this.showAppMenu = false;
        if (e != null) {
	        e.stopPropagation();
	    }
	},
	displayEditMenu: function(event, row) {
            this.currentRow = row;
	    var pos = this.menuPosition(event, -100, 10);
	    Vue.nextTick(function() {
		this.menutop = pos.top + 'px';
		this.menuleft = pos.left + 'px';
	    }.bind(this));
            this.showEditMenu = true;
            this.focusMenu('editMenu');
	    event.stopPropagation();
        },
        editPost: function(event, entry) {
            this.showSocialPostForm = false;
            this.socialPostAction = 'edit';
            let parentPostAuthor = "";
            if (entry.socialPost.parent.ref != null) {
                parentPostAuthor = this.extractOwnerFromPath(entry.socialPost.parent.ref.path);
            }
            this.currentSocialPostEntry = {path: entry.link, socialPost: entry.socialPost, sharer: parentPostAuthor};
            let that = this;
            Vue.nextTick(function() {
                that.showSocialPostForm = true;
            });
            event.stopPropagation();
            this.showEditMenu = false;
        },
        sendFriendRequest: function(entry) {
            let ctx = this.context;
            ctx.getSocialState().thenCompose(function(social) {
                var pendingOutgoingUsernames = [];
		social.pendingOutgoing.toArray([]).map(u => pendingOutgoingUsernames.push(u));
                if (pendingOutgoingUsernames.indexOf(entry.owner) < 0)
                    ctx.sendInitialFollowRequest(entry.owner);
            });
	    this.showFriendMenu = false;
        },
        displayFriendMenu: function(event, row) {
            this.currentRow = row;
	    var pos = this.menuPosition(event, -100, 10);
	    Vue.nextTick(function() {
		this.menutop = pos.top + 'px';
		this.menuleft = pos.left + 'px';
	    }.bind(this));
            this.showFriendMenu = true;
            this.focusMenu('friendMenu');
	    event.stopPropagation();
        },
        removeItemFromDisplay: function(entry) {
            let index = this.data.findIndex(v => v.link === entry.link);
            if (index > -1) {
                this.data.splice(index, 1);
                if (entry.socialPost != null) {
                    let references = entry.socialPost.references().toArray([]);
                    if (references.length > 0) {
                        for(var j = 0 ; j < references.length; j++) {
                            let refPath = references[j].path;
                            let refIndex = this.data.findIndex(v => v.link === refPath);
                            if (refIndex > -1) {
                                this.data.splice(refIndex, 1);
                            }
                        }
                    }
                }
                var i = index;
                for(;i < this.data.length;) {
                    if (this.data[i].indent != null && this.data[i].indent > entry.indent){
                        this.data.splice(index, 1);
                    } else {
                        break;
                    }
                }
            }
        },
        confirmDeletePost: function(message, deletePostFunction, cancelFunction) {
            this.confirm_message= message;
            this.confirm_body='';
            this.confirm_consumer_cancel_func = cancelFunction;
            this.confirm_consumer_func = deletePostFunction;
            this.showConfirm = true;
        },
        deletePost: function(entry) {
            let that = this;
            this.showSocialPostForm = false;
            Vue.nextTick(function() {
                var msg = that.translate("NEWSFEED.DELETE.CONFIRM");
                if (entry.indent == 1) {
                    msg = msg + that.translate("NEWSFEED.POST") + "?";
                } else {
                    msg = msg + that.translate("NEWSFEED.COMMENT") + "?";
                }
                that.confirmDeletePost(msg,
                    () => { that.showConfirm = false;
                        that.deleteSocialPost(entry);
                    },
                    () => { that.showConfirm = false;}
                );
            });
        },
        reduceDeletingAllMediaReferences: function(entry, references, index, future) {
            let that = this;
            if (index == references.length) {
                future.complete(true);
            } else {
                let ref = references[index];
                this.context.getByPath(ref.path).thenApply(function(optFile){
                    let mediaFile = optFile.ref;
                    if (mediaFile != null) {
                        var parentPath = entry.link.substring(0, entry.link.lastIndexOf('/'));
                        parentPath = parentPath.substring(0, parentPath.lastIndexOf('/'));
                        that.deleteFile(parentPath + "/media/" + mediaFile.props.name, mediaFile).thenApply(function(res){
                            that.reduceDeletingAllMediaReferences(entry, references, index + 1, future);
                        }).exceptionally(function(throwable) {
                            that.showMessage(that.translate("NEWSFEED.ERROR.MEDIA.DELETE"));
                            that.reduceDeletingAllMediaReferences(entry, references, index + 1, future);
                        });
                    } else {
                        that.reduceDeletingAllMediaReferences(entry, references, index + 1, future);
                    }
                });
            }
        },
        deleteMediaReferences: function(entry, references) {
            let future = peergos.shared.util.Futures.incomplete();
            this.reduceDeletingAllMediaReferences(entry, references, 0, future);
            return future;
        },
        deleteSocialPost: function(entry) {
            let that = this;
            that.showSpinner = true;
            let socialPost = entry.socialPost;
	    let refs = socialPost.references().toArray([])
            if (refs.length > 0) {
                this.deleteMediaReferences(entry, refs).thenApply(function(result){
                    that.deleteFile(entry.link, entry.file).thenApply(function(res2){
                        if (res2) {
                            that.showSpinner = false;
                            that.removeItemFromDisplay(entry);
                        }
                    });
                });
            } else {
                this.deleteFile(entry.link, entry.file).thenApply(function(res){
                    if (res) {
                        that.showSpinner = false;
                        that.removeItemFromDisplay(entry);
                    }
                });
            }
	    this.showEditMenu = false;
        },
        deleteFile: function(filePathStr, file) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            let filePath = this.convertToPath(filePathStr);
            let parentPath = filePathStr.substring(0, filePathStr.lastIndexOf('/'));
            this.context.getByPath(parentPath).thenApply(function(optParent){
                that.context.getByPath(filePathStr).thenApply(function(updatedFileOpt){
                    if (updatedFileOpt.ref != null) {
                        updatedFileOpt.ref.remove(optParent.get(), filePath, that.context).thenApply(function(b){
                            future.complete(true);
                        }).exceptionally(function(throwable) {
                            that.showMessage(that.translate("NEWSFEED.ERROR.POST.DELETE"));
                            that.showSpinner = false;
                            future.complete(false);
                        });
                    } else {
                        future.complete(true);
                    }
                });
            }).exceptionally(function(throwable) {
                that.showMessage(that.translate("NEWSFEED.ERROR.POST.DELETE"));
                that.showSpinner = false;
                future.complete(false);
            });
            return future;
        },
        getGroupUid: function(groupName) {
            return this.groups.groupsNameToUid[groupName];
        },
        addComment: function(event, entry) {
            this.showSocialPostForm = false;
            this.socialPostAction = 'reply';
            var cap = entry.cap;
            if (cap == null) {
                cap = entry.file.readOnlyPointer();
            }
            this.currentSocialPostEntry = {path: entry.link, socialPost: entry.socialPost, file: entry.file, cap: cap, sharer: entry.sharer};
            let that = this;
            Vue.nextTick(function() {
                that.showSocialPostForm = true;
            });
            event.stopPropagation();
        },
        getFileSize: function(props) {
                var low = props.sizeLow();
                if (low < 0) low = low + Math.pow(2, 32);
                return low + (props.sizeHigh() * Math.pow(2, 32));
        },
        loadPost: function(file, future) {
            let that = this;
            const props = file.getFileProperties();
            file.getInputStream(this.context.network, this.context.crypto, props.sizeHigh(), props.sizeLow(), function(read){})
                .thenApply(function(reader) {
                    var size = that.getFileSize(props);
                    var data = convertToByteArray(new Int8Array(size));
                    reader.readIntoArray(data, 0, data.length).thenApply(function(read){
                        let socialPost = peergos.shared.util.Serialize.parse(data, c => peergos.shared.social.SocialPost.fromCbor(c));
                        future.complete({socialPost: socialPost, file: file});
                    });
            }).exceptionally(function(throwable) {
                that.showMessage(that.translate("NEWSFEED.ERROR.POST.LOAD"));
                future.complete(null);
            });
        },
        loadFile: function(path, file) {
            let future = peergos.shared.util.Futures.incomplete();
            let isPost = path.includes("/.posts/");
            if (isPost) {
                this.loadPost(file, future);
            } else {
                future.complete(null);
            }
            return future;
        },
        loadFiles: function(incomingPairs) {
            let future = peergos.shared.util.Futures.incomplete();
            let that = this;
            let accumulator = [];
            let pairs = incomingPairs.filter(pair => !that.alreadySeen(pair.left.path));
            if (pairs.length == 0) {
                future.complete(accumulator);
            } else {
                pairs.forEach(currentPair => {
                    that.loadFile(currentPair.left.path, currentPair.right).thenApply(result => {
                        that.addToSeen(currentPair.left.path);
                        let socialPost = result ? result.socialPost : null;
                        let fullPath = that.toPathKey(currentPair.left.path);
                        let isChat = fullPath.includes("/.messaging/") ? true : false;
                        accumulator = accumulator.concat({isChat: isChat, entry: currentPair.left, path: fullPath, socialPost: socialPost, file: currentPair.right});
                        if (accumulator.length == pairs.length) {
                            future.complete(accumulator);
                        }
                    });
                });
            }
            return future;
        },
        comparePaths: function(path1, path2) {
            let left = this.toPathKey(path1);
            let right = this.toPathKey(path2);
            return left == right;
        },
        convertToPath: function(dir) {
            let pathKey = this.toPathKey(dir);
            return peergos.client.PathUtils.directoryToPath(pathKey.split('/'));
        },
        toPathKey: function(path) {
            return path.startsWith("/") ? path.substring(1) : path;
        },
        addToSeen: function(path) {
            let fullPath = this.toPathKey(path);
            this.seenPosts.set(fullPath, "");
        },
        alreadySeen: function(path) {
            let fullPath = this.toPathKey(path);
            return this.seenPosts.get(fullPath) != null;
        },
        extractOwnerFromPath: function(path) {
            let fullPath = this.toPathKey(path);
            return fullPath.substring(0, fullPath.indexOf("/"));
        },
        loadAllMediaPosts: function(refs, future) {
            let that = this;
            let mediaMap = new Map();
            if (refs.length == 0) {
                future.complete(mediaMap);
            } else {
                var loadedCount = 0;
                refs.forEach(ref => {
                    that.context.getFile(ref).thenApply(optFile => {
                        loadedCount++;
                        let mediaFile = optFile.ref;
                        if (mediaFile != null) {
                            let fullPath = that.toPathKey(ref.path);
                            mediaMap.set(fullPath, {cap: ref.cap, path: fullPath, socialPost: null, file: mediaFile});
                        }
                        if (loadedCount == refs.length) {
                            future.complete(mediaMap);
                        }
                    });
                });
            }
        },
        loadMediaPosts: function(sharedPosts) {
            let future = peergos.shared.util.Futures.incomplete();
            let refs = [];
            let that = this;
            for(var i = 0; i < sharedPosts.length; i++) {
                let post = sharedPosts[i].socialPost;
                if (post != null) {
                    if (post.parent.ref != null) {
                        let isPost = post.parent.ref.path.includes("/.posts/");
                        if (!isPost) {
                            let path = post.parent.ref.path;
                            let index = sharedPosts.findIndex(v => that.comparePaths(v.path, path));
                            if (index == -1) {
                                //eg we shared a file that another has commented on
                                if (refs.findIndex(v => that.comparePaths(v.path, path)) == -1) {
                                    refs.push(post.parent.ref);
                                }
                            }
                        }
                    }
                    let references = post.references().toArray([]);
                    if (references.length > 0) {
                        references.forEach(mediaRef => {
                            if (refs.findIndex(v => that.comparePaths(v.path, mediaRef.path)) == -1) {
                                refs.push(mediaRef);
                            }
                        });
                    }
                }
            }
            this.loadAllMediaPosts(refs, future);
            return future;
        },
        loadAllCommentPosts: function(refs, future) {
            let that = this;
            // what came for each entry, with the replies to it, newest first. A comment whose keys changed is listed
            // again, as its earlier entry no longer opens: the earliest that does counts
            let found = [];
            let complete = () => future.complete(found.filter((f, i) => ! found.some((v, j) => j > i && v[0].path == f[0].path)).flat());
            if (refs.length == 0) {
                complete();
            } else {
                var loadCount = 0;
                that.lastComment = Date.now();
                refs.reverse().forEach((ref, i) => {
                    let loaded = that.loadFileFromRef(ref);
                    // the home server of whoever wrote it can be away, and the whole feed waits for each comment:
                    // once none has come in for 5 s, it does without the others
                    let wait = () => Date.now() - that.lastComment < 5000 ? setTimeout(wait, 200) : loaded.complete(null);
                    wait();
                    loaded.thenApply(result => {
                        if (result == null) {
                            loadCount++;
                            if (loadCount == refs.length) {
                                complete();
                            }
                        } else {
                            that.lastComment = Date.now();
                            let fullPath = that.toPathKey(ref.path);
                            that.addToSeen(fullPath);
                            let socialPost = result.socialPost;
                            found[i] = [{cap: ref.cap, path: fullPath, socialPost: socialPost, file: result.file}];
                            let references = socialPost.comments.toArray([]);
                            references.forEach(ref => that.noteIntroduction(socialPost, ref));
                            let future2 = peergos.shared.util.Futures.incomplete();
                            that.loadAllCommentPosts(references.slice(), future2);
                            future2.thenApply(result => {
                                // each branch's replies, not only the last to finish
                                found[i] = found[i].concat(result);
                                loadCount++;
                                if (loadCount == refs.length) {
                                    complete();
                                }
                            });
                        }
                    });
                });
            }
        },
        loadFileFromRef: function(ref) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            that.context.getFile(ref).thenApply(optFile => {
                let file = optFile.ref;
                if (file != null) {
                    that.loadFile(ref.path, file).thenApply(result => {
                        future.complete(result);
                    });
                } else {
                    future.complete(null);
                }
            });
            return future;
        },
        loadCommentPosts: function(sharedPosts) {
            let future = peergos.shared.util.Futures.incomplete();
            let refs = [];
            let that = this;
            for(var i = 0; i < sharedPosts.length; i++) {
                let post = sharedPosts[i].socialPost;
                if (post != null) {
                    let references = post.comments.toArray([]);
                    references.forEach(ref => {
                        that.noteIntroduction(post, ref);
                        let fullRefPath = that.toPathKey(ref.path);
                        if (! refs.some(v => v.equals(ref))
                            && sharedPosts.findIndex(v => that.comparePaths(v.path, fullRefPath)) == -1) {
                            refs.push(ref);
                        }
                    });
                }
            }
            this.loadAllCommentPosts(refs, future);
            return future;
        },
        loadAllParentPosts: function(incomingSharedPosts, future) {
            let that = this;
            let accumulator = [];
            let sharedPosts = incomingSharedPosts.filter(s => s.socialPost.parent.ref != null
                && s.socialPost.parent.ref.path.includes("/.posts/")
                && !that.alreadySeen(s.socialPost.parent.ref.path));

            if (sharedPosts.length == 0) {
                future.complete(accumulator);
            } else {
                var loadCount = 0;
                sharedPosts.forEach(sharedPost => {
                    let post = sharedPost.socialPost;
                    that.loadFileFromRef(post.parent.ref).thenApply(result => {
                        if (result == null) {
                            loadCount++;
                            if (loadCount == sharedPosts.length) {
                                future.complete(accumulator);
                            }
                        } else {
                            let fullPath = that.toPathKey(post.parent.ref.path);
                            that.addToSeen(fullPath);
                            let sharedPost = {cap: post.parent.ref.cap, path: fullPath, socialPost: result.socialPost, file: result.file};
                            accumulator = accumulator.concat(sharedPost);

                            let future2 = peergos.shared.util.Futures.incomplete();
                            that.loadAllParentPosts([sharedPost], future2);
                            future2.thenApply(result => {
                                // each branch's parents, not only the last to finish
                                accumulator = accumulator.concat(result);
                                loadCount++;
                                if (loadCount == sharedPosts.length) {
                                    future.complete(accumulator);
                                }
                            });
                        }
                    });
                });
            }
        },
        loadParentPosts: function(sharedPosts) {
            let future = peergos.shared.util.Futures.incomplete();
            let filteredSharedPosts = [];
            for(var i = 0; i < sharedPosts.length; i++) {
                let post = sharedPosts[i].socialPost;
                if (post != null) {
                    filteredSharedPosts.push(sharedPosts[i]);
                }
            }
            this.loadAllParentPosts(filteredSharedPosts, future);
            return future;
        },
        processItems: function(items) {
            var that = this;
            var future = peergos.shared.util.Futures.incomplete();
            if (items.length == 0 ) {
                future.complete(0);
            } else {
                that.buildTimeline(items).thenApply(function(allTimelineEntries) {
                    that.data = allTimelineEntries;
                    future.complete(allTimelineEntries.length);
                });
            }
            return future;
        },
        filterSharedItems: function(items) {
            let filteredSharedItems = [];
            for(var i=0; i < items.length; i++) {
                let currentSharedItem = items[i];
                if (!currentSharedItem.path.startsWith("/" + currentSharedItem.owner + "/.profile/")
                    && !currentSharedItem.path.startsWith("/" + currentSharedItem.owner + "/shared/.")) { //groups
                    filteredSharedItems.push(currentSharedItem);
                }
            }
            return filteredSharedItems;
        },
        requestMoreResults: function() {
            let that = this;
            if (that.noMoreResults || that.requestingMoreResults) {
                return;
            }
            that.showSpinner = true;
            that.requestingMoreResults = true;
            this.requestMoreResultsRecursive(0);
        },
        requestMoreResultsRecursive: function(itemCount) {
            let that = this;
            let startIndex = Math.max(0, this.pageEndIndex - this.pageSize);
            this.retrieveResults(startIndex, this.pageEndIndex).thenApply(function(additionalItems) {
               that.pageEndIndex = startIndex;
               let items = that.filterSharedItems(additionalItems.reverse());
               if (items.length == 0 && that.pageEndIndex == 0) {
                    that.showSpinner = false;
                    that.requestingMoreResults = false;
                    that.noMoreResults = true;
                    that.data = that.data.concat({isLastEntry: true});
               } else {
                    that.processItems(items).thenApply(function(addedCount) {
                        let itemsAddedSoFar = addedCount + itemCount;
                        if (itemsAddedSoFar < that.pageSize) {
                            that.requestMoreResultsRecursive(itemsAddedSoFar);
                        } else {
                            that.requestingMoreResults = false;
                            that.showSpinner = false;
                        }
                    });
               }
            }).exceptionally(function(throwable) {
                that.showMessage(throwable.getMessage());
                that.showSpinner = false;
                that.requestingMoreResults = false;
            });
        },
        showMessage: function(title, body) {
            let bodyText = body == null ? '' : body;
            this.$toast.error(title + bodyText, {timeout:false, id: 'error'})
        },
        joinConversation: function (entry) {
            let that = this;
            that.showSpinner = true;
            this.messenger.cloneLocallyAndJoin(entry.file).thenApply(res => {
                that.showSpinner = false;
                entry.isNewChat = false;
                that.openConversation(entry);
            }).exceptionally(function(throwable) {
                that.showSpinner = false;
                if (throwable.getMessage().startsWith('Child already exists with name:')) {
                    that.openConversation(entry);
                } else {
                    console.log("Unable to join Chat. Error:" + throwable.getMessage());
                    that.showMessage(that.translate("NEWSFEED.ERROR.CHAT.JOIN"));
                }
            });
        },
        openConversation: function (entry) {
            let that = this;
            let app = this.sandboxedApps.appsInstalled.slice().filter(app => app.name == entry.appName);
            let appName = this.extractChatAppName(entry.appName);
            if (app.length == 0) {
                var pathStr = '/peergos/recommended-apps/' + appName + '/';
                this.context.getByPath(pathStr + 'peergos-app.json').thenApply(propsFileOpt => {
                    if (propsFileOpt.ref != null) {
                        that.installApp(entry, propsFileOpt.ref, pathStr, appName);
                    } else {
                        that.folderPickerBaseFolder = "/" + that.context.username;
                        that.selectedFoldersFromPicker = function (chosenFolders) {
                            if (chosenFolders.length == 1) {
                                let installPathString = chosenFolders[0] + "/";
                                that.context.getByPath(installPathString + 'peergos-app.json').thenApply(appPropsFileOpt => {
                                    if (appPropsFileOpt.ref != null) {
                                        that.installApp(entry, appPropsFileOpt.ref, installPathString, appName);
                                    } else {
                                        that.showMessage(that.translate("NEWSFEED.APP.ABSENT").replace("$NAME", appName));
                                    }
                                });
                            } else {
                                that.showMessage(that.translate("NEWSFEED.APP.ABSENT").replace("$NAME", appName));
                            }
                            that.showFolderPicker = false;
                        };
                        that.showFolderPicker = true;
                    }
                });
            } else {
                this.launchApp(entry);
            }
        },
        installApp(entry, propsFile, pathStr, appName) {
            let that = this;
            that.appInstallPropsFile = propsFile;
            that.appInstallFolder = pathStr;
            that.appInstalledEntry = entry;
            if (entry.appName != appName) {
                that.templateInstanceAppName = entry.appName;
                that.templateInstanceChatId = that.extractChatUUIDFromPath(entry.path);
                that.getChatAppTitle(that.templateInstanceChatId).thenApply(metadata => {
                    that.templateInstanceTitle = metadata.title;
                    that.templateAppIconBase64 = metadata.iconBase64;
                    that.showAppInstallation = true;
                });
            } else {
                that.templateInstanceAppName = "";
                that.templateInstanceChatId = "";
                that.templateInstanceTitle = "";
                that.templateAppIconBase64 = "";
                that.showAppInstallation = true;
            }
        },
        appInstallSuccess(appName) {
            this.launchApp(this.appInstalledEntry);
        },
        launchApp(entry) {
            if (entry.isChat) {
                this.showAppSandbox = true;
                this.sandboxAppName = entry.appName;
                this.sandboxAppChatId = this.extractChatUUIDFromPath(entry.path);
            } else {
                this.openFileOrDir(entry.appName, entry.path, {filename: entry.file.getName()})
            }
        },
        closeAppInstallation() {
            this.showAppInstallation = false;
        },
        closeAppSandbox() {
            this.showAppSandbox = false;
            this.sandboxAppName = '';
            this.sandboxAppChatId = '';
            this.currentFile = null;
            this.currentPath = null;
            this.currentProps = null;
            if(this.htmlAnchor.length > 0) {
                let file = this.appInstalledEntry.file;
                let filename = file.getName();
                let writable = file.isWritable();
                let userApps = this.availableAppsForFile(file);
                var args = {filename:filename}
                if (userApps.length == 1) {
                    this.openFileOrDir(userApps[0].name, this.appInstalledEntry.path, args, writable);
                } else {
                    let inbuiltApps = this.getInbuiltApps(file)
                    this.openFileOrDir(inbuiltApps[0].name, this.appInstalledEntry.path, args, writable);
                }
                this.appInstalledEntry = null;
            }
            this.htmlAnchor = "";
        },
        openTile: function (entry) {
            let app = entry.tile.kind == 'builtin' ? "Calendar" : entry.tile.name;
            this.openFileOrDir(app, entry.path, {filename: entry.file.getName()});
        },
        viewFolder: function (entry) {
            this.openFileOrDir("Drive", entry.path, {filename:""})
        },
        view: function (event, entry) {
            let type = entry.file.props.getType();
            if(type == "image" || type == "audio" || type == "video") {
                this.openInGallery(entry);
            } else {
                this.viewAction(event, entry.path, entry.file);
            }
        },
        viewAction: function(event, path, file) {
            if (file.isDirectory()) {
                let pathParts = ('/' + path).split("/");
                if (pathParts.length == 6 && pathParts[0] == '' &&
                    pathParts[2] == '.apps' &&
                    pathParts[3] == 'calendar' &&
                    pathParts[4] == 'data') {
                    this.openFileOrDir("Calendar", path, {filename:""});
                } else {
                    this.openFileOrDir("Drive", path, {filename:""});
                }
            } else {
                let userApps = this.availableAppsForFile(file);
                let inbuiltApps = this.getInbuiltApps(file);
                if (userApps.length == 0) {
                    if (inbuiltApps.length == 1) {
                        if (inbuiltApps[0].name == 'hex' || inbuiltApps[0].name == 'editor') {
                            let recommendedApp = this.getRecommendedViewer(file);
                            if (recommendedApp != null) {
                                this.navigateToRecommendedApps(recommendedApp, inbuiltApps[0].name, file, path);
                            }else {
                                this.openFileOrDir(inbuiltApps[0].name, path, {filename:file.isDirectory() ? "" : file.getName()})
                            }
                        } else {
                            this.openFileOrDir(inbuiltApps[0].name, path, {filename:file.isDirectory() ? "" : file.getName()})
                        }
                    } else {
                        this.showAppContextMenu(event, inbuiltApps, userApps, path, file);
                    }
                } else {
                    this.showAppContextMenu(event, inbuiltApps, userApps, path, file);
                }
            }
        },
        navigateToRecommendedApps: function(appName, fallbackAppName, file, filePath) {
            let that = this;
            let path = "/peergos/recommended-apps/";
            this.context.getByPath(path + "index.html").thenApply(function(fileOpt){
                if (fileOpt.ref != null && fileOpt.get().getFileProperties().sizeLow() > 20) {
                    that.$toast(that.translate("DRIVE.INSTALL_DEDICATED_APP"), {timeout:false});
                    that.sandboxAppName = '$$app-gallery$$';
                    that.currentFile = fileOpt.get();
                    that.currentPath = path;
                    that.htmlAnchor = appName;
                    that.appInstalledEntry = {file: file, path: filePath};
                    that.showAppSandbox = true;
                } else {
                    that.openFileOrDir(fallbackAppName, filePath, {filename:file.isDirectory() ? "" : file.getName()})
                }
            });
        },
        showAppContextMenu(event, inbuiltApps, userApps, path, file) {
            let appOptions = [];
            for(var i = 0; i < userApps.length; i++) {
                let app = userApps[i];
                let option = {'name': app.name, 'path': path, 'file': file, 'contextMenuText': app.contextMenuText};
                appOptions.push(option);
            }
            for(var i = 0; i < inbuiltApps.length; i++) {
                let app = inbuiltApps[i];
                let option = {'name': app.name, 'path': path, 'file': file, 'contextMenuText': app.contextMenuText};
                appOptions.push(option);
            }
            this.availableApps = appOptions;
            var pos = this.menuPosition(event, 0, 0);
            Vue.nextTick(function() {
                this.menutop = pos.top + 'px';
                this.menuleft = pos.left + 'px';
            }.bind(this));
            this.showAppMenu = true;
            this.focusMenu('appMenu');
            event.stopPropagation();
        },
        appOpen(event, appName, path, file) {
            this.closeMenus(event);
            this.availableApps = [];
            this.openFileOrDir(appName, path, {filename:file.isDirectory() ? "" : file.getName()})
        },
        viewMediaList: function (mediaList, mediaIndex) {
            let files = [];
            for(var i = mediaIndex; i < mediaList.length; i++) {
                files.push(mediaList[i].file);
            }
            for(var j = 0; j < mediaIndex; j++) {
                files.push(mediaList[j].file);
            }
            this.filesToViewInGallery = files;
            this.showEmbeddedGallery = true;
        },
        openInGallery: function (entry) {
            this.filesToViewInGallery = [entry.file];
            this.showEmbeddedGallery = true;
        },
        isBlockedUser: function(username) {
            return username != null && this.socialData.blocked.indexOf(username) > -1;
        },
        // decided when shown rather than when the item is built, as the blocked list can arrive after the feed
        isHidden: function(item) {
            return item.hiddenBlocked || this.isBlockedUser(item.author) || this.isBlockedUser(item.owner);
        },
        canComment: function(item) {
            if (item.isDirectory || this.isHidden(item)) {
                return false;
            }
            let isFriend = this.friendnames.indexOf(item.sharer) > -1;
            let isFollower = this.followernames.indexOf(item.sharer) > -1;
            return item.sharer == this.context.username || isFriend || isFollower;
        },
        canLoadProfile: function(sharer) {
            let isFriend = this.friendnames.indexOf(sharer) > -1;
            let isFollowing = this.followingnames.indexOf(sharer) > -1;
            return isFriend || isFollowing;
        },
        // the first letter of a name, for the round mark where there is no profile photo
        initialOf: function(name) {
            return name ? name.charAt(0).toUpperCase() : "";
        },
        // how far a reply sits in from the post that starts its thread, which sits at the edge
        threadIndent: function(item) {
            return (Math.max(0, item.indent - 1) * 16) + "px";
        },
        fromUTCtoLocal: function(dateTime) {
            let date = new Date(dateTime.toString() + "+00:00");//adding UTC TZ in ISO_OFFSET_DATE_TIME ie 2021-12-03T10:25:30+00:00
            let formatted = date.getFullYear() + '-' + (date.getMonth() + 1) + '-' + date.getDate()
                + ' ' + (date.getHours() < 10 ? '0' : '') + date.getHours()
                + ':' + (date.getMinutes() < 10 ? '0' : '') + date.getMinutes()
                + ':' + (date.getSeconds() < 10 ? '0' : '') + date.getSeconds();
            return formatted;
        },
        isNewChat: function(filePath, isChat) {
            let pathParts = filePath.split('/').filter(n => n.length > 0);
            if (pathParts[1] != ".messaging") {
                return false;
            }
            let uuid = pathParts[2];
            if(this.knownChats.findIndex(v => v.chatUuid == uuid) == -1) {
                return true;
            } else {
                return false;
            }
        },
        isSharedCalendar: function(path) {
            //TODO move this into the universal get icon for file method
            let pathParts = path.split("/");
            return pathParts.length == 5 &&
                pathParts[1] == '.apps' &&
                pathParts[2] == 'calendar' &&
                pathParts[3] == 'data';
        },

        createTimelineEntry: function(filePath, entry, socialPost, file, isChat) {
            var displayFilename = true;
            let info = " shared";
            let isMedia = entry== null && socialPost == null  && filePath.includes("/.posts/") && filePath.includes("/media/") ? true : false;

            let sharer = entry != null ? entry.sharer : this.extractOwnerFromPath(filePath);
            if (sharer == this.context.username) {
                info = this.translate("NEWSFEED.YOU") + info;
            }
            let owner = entry != null ? entry.owner : this.extractOwnerFromPath(filePath);
            if (socialPost == null && filePath.includes("/.posts/")) {
                displayFilename = false;
            }
            if(entry != null && entry.cap.isWritable() ) {
                info = info + " " + this.translate("NEWSFEED.WRITEACCESS");
            }
            let props = file.props;
            var isSharedCalendar = false;
            if (this.isSharedCalendar(filePath)) {
                isSharedCalendar = true;
            }
            var appName = "";
            if (props.isDirectory) {
                if (isSharedCalendar) {
                    info = info + " " + this.translate("NEWSFEED.ACAL"); // - " + props.name;
                    displayFilename = false;
                } else if(isChat) {
                    appName = this.extractChatApp(filePath);
                    let app = this.sandboxedApps.appsInstalled.slice().filter(app => app.name == appName);
                    if (app.length > 0) {
                        info = this.translate("NEWSFEED.INVITED.APP") + " " + app[0].displayName;
                    } else {
                        let actualAppName = this.extractChatAppName(appName);
                        let formattedAppName = actualAppName.substring(0,1).toUpperCase() + actualAppName.substring(1);
                        info = this.translate("NEWSFEED.INVITED.APP") + " " + formattedAppName;
                    }
                    displayFilename = false;
                } else {
                    info = info + " " + this.translate("NEWSFEED.FOLDER");
                }
            } else if (props.getType() == 'calendar') {
                info = info + " " + this.translate("NEWSFEED.ANEVENT");
                displayFilename = false;
            } else {
                info = info + " " + this.translate("NEWSFEED.FILE");
            }
            if (entry !=null && entry.sharer != entry.owner) {
                info = info + " " + this.translate("NEWSFEED.OWNED") + " " + entry.owner;
            }
            if (!isChat) {
                info = info + ": ";
            }
            let path = props.isDirectory ? filePath : filePath.substring(0, filePath.lastIndexOf(props.name) -1);
            let name = props.name.length > 30 ? props.name.substring(0,27) + '...' : props.name;
            let fileType = isSharedCalendar ? 'calendar' : props.getType();
            let isPost = socialPost != null;
            var status = "";
            if (isPost) {
                let isReply = socialPost.parent.ref != null;
                var identity = socialPost.author == this.context.username ? this.translate("NEWSFEED.YOU")+" " : "";

                info = isReply ? "commented at " : "posted at ";
                info = identity + info;
                info = info + this.fromUTCtoLocal(socialPost.postTime);
                name = socialPost.body.toArray([])[0].inlineText();
                if (socialPost.previousVersions.toArray([]).length > 0) {
                    status = "["+this.translate("NEWSFEED.EDITED")+"]";
                }
            }
            let isNewChat = this.isNewChat(filePath, isChat);
            // comments and parent posts are loaded directly, so anything from a blocked user is hidden here
            let author = socialPost != null ? socialPost.author : owner;
            let hiddenBlocked = this.isBlockedUser(author) || this.isBlockedUser(owner);
            if (hiddenBlocked) {
                info = "";
                name = "";
                status = "";
            }
            let item = {
                sharer: sharer,
                sharerThumbnail: "",
                owner: owner,
                info: info,
                link: filePath,
                cap: entry == null ? null : entry.cap,
                path: path,
                name: name,
                fullName: props.name,
                hasThumbnail: ! hiddenBlocked && props.thumbnail.ref != null,
                thumbnail: hiddenBlocked || props.thumbnail.ref == null ? null : file.getBase64Thumbnail(),
                isDirectory: props.isDirectory,
                file: file,
                isLastEntry: false,
                displayFilename: displayFilename,
                fileType: fileType,
                isPost: isPost,
                socialPost: socialPost,
                indent: 1,
                status: status,
                isMedia: isMedia,
                isChat: isChat,
                isNewChat: isNewChat,
                appName: appName,
                author: author,
                hiddenBlocked: hiddenBlocked,
                tile: hiddenBlocked || isPost || isMedia || isChat ? null : this.tileFor(file, filePath)
            };
            if (! hiddenBlocked)
                this.lookUpIntroduction(item, entry);
            return item;
        },
        // A stranger's item a friend reshared may come with the owner's introduction, to ask them through it. Only
        // the friend's own files are read here: the owner's server isn't asked until the request is sent.
        lookUpIntroduction: function(item, entry) {
            if (entry == null || item.owner == this.context.username || item.owner == item.sharer
                    || item.sharer == this.context.username || this.canLoadProfile(item.owner))
                return;
            let that = this;
            this.context.getIntroduction(entry).thenApply(link => {
                if (link != null)
                    that.introductions[item.link] = {link: link, via: item.sharer};
            });
        },
        // a friend's post carries the introductions of strangers who commented on it
        noteIntroduction: function(post, ref) {
            let link = post.getIntroduction(ref);
            if (link != null)
                this.introductions[this.toPathKey(ref.path)] = {link: link, via: post.author};
        },
        requestViaIntroduction: function(row) {
            let that = this;
            let link = this.introductions[row.link].link;
            this.showFriendMenu = false;
            this.context.sendFollowRequestToLink(link).thenApply(sent => {
                delete that.introductions[row.link];
                that.$toast(that.translate("SOCIAL.SENT"));
            }).exceptionally(t => {
                that.$toast.error(that.uriDecode(t.getMessage()), {timeout: false, id: 'introduction'});
            });
        },
        getFileIconClass: function(file) {
            return this.getFileIcon(file);
        },
	    retrieveUnSeen: function(startIndex, requestSize, results) {
	        var future = peergos.shared.util.Futures.incomplete();
	        this.retrieveUnSeenWithFuture(startIndex, requestSize, results, future);
	        return future;
        },
	    retrieveUnSeenWithFuture: function(startIndex, requestSize, results, future) {
	        // by its size, as another device can have seen what this one hasn't listed yet
	        if (startIndex >= this.socialFeed.getFeedSize()) {
	            future.complete(results);
	        } else {
                var ctx = this.context;
                let that = this;
                this.socialFeed.getShared(startIndex, startIndex + requestSize, ctx.crypto, ctx.network).thenApply(function(items) {
                    let allEntries = items.toArray();
                    let newIndex = startIndex + allEntries.length;
                    let seenElsewhere = newIndex <= that.socialFeed.getLastSeenIndex();
                    (seenElsewhere ? peergos.shared.util.Futures.of(true) : that.socialFeed.setLastSeenIndex(newIndex)).thenApply(function(res) {
                        that.retrieveUnSeenWithFuture(newIndex, requestSize, results.concat(allEntries), future);
                    }).exceptionally(function(throwable) {
                        that.showMessage(throwable.getMessage());
                        that.showSpinner = false;
                    });
                }).exceptionally(function(throwable) {
                    that.showMessage(throwable.getMessage());
                    that.showSpinner = false;
                });
            }
            return future;
        },
	    retrieveResults: function(startIndex, endIndex) {
	        var future = peergos.shared.util.Futures.incomplete();
	        if(startIndex < 0 || startIndex >= endIndex) {
    	        future.complete([]);
	            return future;
	        }
            var ctx = this.context;
            this.socialFeed.getShared(startIndex, endIndex, ctx.crypto, ctx.network).thenApply(function(items) {
                future.complete(items.toArray());
            }).exceptionally(function(throwable) {
                future.completeExceptionally(throwable);
            });
            return future;
	    },
        populateTimeline: function(entries) {
            let allTimelineEntries = [];
            let usernameMap = new Map();
            let that = this;
            for(var j = 0; j < entries.length; j++) {
                let indentedRow = entries[j];
                let item = indentedRow.item;
                let timelineEntry = this.createTimelineEntry(item.path, item.entry, item.socialPost, item.file, item.isChat);
                let sharer = usernameMap.get(timelineEntry.sharer);
                if (sharer == null) {
                    if (timelineEntry.sharer == this.context.username || this.friendnames.indexOf(timelineEntry.sharer) > -1) {
                        usernameMap.set(timelineEntry.sharer, [timelineEntry]);
                    }
                } else {
                    sharer.push(timelineEntry);
                }
                timelineEntry.indent = indentedRow.indent;
                allTimelineEntries.push(timelineEntry);
                let mediaList = indentedRow.mediaList;
                if (mediaList.length > 0) {
                    for(var k=0; k < mediaList.length; k++) {
                        let mediaTimelineEntry = this.createTimelineEntry(mediaList[k].path, null, null, mediaList[k].file, null);
                        mediaTimelineEntry.indent = indentedRow.indent;
                        allTimelineEntries.push(mediaTimelineEntry);
                    }
                }
            }
            usernameMap.forEach(function(timelineEntries, username) {
                let existingThumbnail = that.sharerThumbnailCache.get(username);
                if (existingThumbnail != null) {
                    timelineEntries.forEach( entry => {
                        entry.sharerThumbnail = existingThumbnail;
                    });
                }
                peergos.shared.user.ProfilePaths.getProfile(username, that.context).thenApply(profile => {
                    var base64Image = "";
                    if (profile.profilePhoto.isPresent()) {
                        var str = "";
                        let data = profile.profilePhoto.get();
                        for (let i = 0; i < data.length; i++) {
                            str = str + String.fromCharCode(data[i] & 0xff);
                        }
                        if (data.byteLength > 0) {
                            timelineEntries.forEach( entry => {
                                entry.sharerThumbnail = "data:image/png;base64," + window.btoa(str);
                                that.sharerThumbnailCache.set(username, entry.sharerThumbnail);
                            });
                        }
                    }
                }).exceptionally(function(throwable) {
                    console.log('unable to get profile for user:' + username);
                });
            });
            return allTimelineEntries;
        },
        Tree: function(thisRef) {
            this.methodCtx = thisRef;
            this.root = new this.methodCtx.TreeNode(null, "", null, null);
            this.nodeLookupMap = new Map();
            this.lookup = function(path) {
                return path == null ? this.root : this.nodeLookupMap.get(path);
            }
            this.addChild = function(parentPath, item, mediaList) {
                let parent = this.lookup(parentPath);
                if (parent == null) {
                    return null;
                }
                let path = this.methodCtx.toPathKey(item.path);
                let node = new this.methodCtx.TreeNode(parent, path, item, mediaList);
                this.nodeLookupMap.set(path, node);
                parent.addChild(node);
                return node;
            }
            this.collect = function() {
                let accumulator = [];
                this.recurseCollect(this.root, 0, accumulator);
                return accumulator.slice(1);
            }
            this.recurseCollect = function(node, depth, accumulator) {
                accumulator.push(new this.methodCtx.IndentedRow(depth, node.item, node.mediaList));
                let that = this;
                let sortedChildren = node.children.sort(function (a, b) {
                    let aVal = a.item.socialPost != null ? that.methodCtx.extractSocialPostCreationTimestamp(a.item.socialPost)
                        : a.item.file.getFileProperties().created;
                    let bVal = b.item.socialPost != null ? that.methodCtx.extractSocialPostCreationTimestamp(b.item.socialPost)
                        : b.item.file.getFileProperties().created;
                    if (depth == 0) {
                        return bVal.compareTo(aVal);
                    } else {
                        return aVal.compareTo(bVal);
                    }
                });
                node.children = sortedChildren;
                node.children.forEach(each => {
                    that.recurseCollect(each, depth + 1, accumulator);
                });
            }
        },
        TreeNode: function(parent, path, item, mediaList) {
            this.path = path;
            this.item = item;
            this.mediaList = mediaList;
            this.children = [];
            this.parent = parent;
            this.addChild = function(node) {
                this.children.push(node);
            }
        },
        IndentedRow: function(indent, item, mediaList) {
            this.indent = indent;
            this.item = item;
            this.mediaList = mediaList;
        },
        isStartOfThread: function(item) {
            if (item.socialPost.parent.ref != null) {
                return false;
            }
            return true;
        },
        organiseEntries: function(sharedItems, mediaMap) {
            let that = this;
            let sharedItemsMap = new Map();
            sharedItems.forEach(item => {
                if (item.socialPost == null) {
                    sharedItemsMap.set(that.toPathKey(item.path), item);
                }
            });
            sharedItems.reverse().forEach(item => {
                if (that.sharedItemsProcessedMap.get(that.toPathKey(item.path)) != null) {
                    //already processed, skip to next
                } else if (item.socialPost == null) {
                    that.entryTree.addChild(null, item, []);
                } else {
                    let wasCommentOnSharedItem = false;
                    if (item.socialPost.parent.ref != null && !item.socialPost.parent.ref.path.includes("/.posts/")) {
                        let path = that.toPathKey(item.socialPost.parent.ref.path);
                        if (that.entryTree.lookup(path) == null) {
                            var sharedItemParent = mediaMap.get(path);
                            if (sharedItemParent == null) {
                                sharedItemParent = sharedItemsMap.get(path);
                                if (sharedItemParent != null) {
                                    that.sharedItemsProcessedMap.set(that.toPathKey(sharedItemParent.path), sharedItemParent);
                                    that.entryTree.addChild(null, sharedItemParent, []);
                                }
                            } else {
                                that.entryTree.addChild(null, sharedItemParent, []);
                                that.sharedItemsProcessedMap.set(that.toPathKey(sharedItemParent.path), sharedItemParent);
                            }
                        }
                        wasCommentOnSharedItem = true;
                    }

                    let references = item.socialPost.references().toArray([]);
                    var mediaList = [];
                    if (references.length > 0){
                        for(var j = 0; j < references.length; j++) {
                            let media = mediaMap.get(that.toPathKey(references[j].path));
                            if (media != null) {
                                mediaList.push(media);
                            }
                        }
                    }
                    if (!wasCommentOnSharedItem && that.isStartOfThread(item)) {
                        that.entryTree.addChild(null, item, mediaList);
                    } else {
                        let parentPath = that.toPathKey(item.socialPost.parent.ref.path);
                        that.entryTree.addChild(parentPath, item, mediaList);
                    }
                }
            });
            return that.entryTree.collect();
        },
        extractSocialPostCreationTimestamp(socialPost) {
            if (socialPost.previousVersions.isEmpty()) {
                return socialPost.postTime;
            } else {
                let previousVersions = socialPost.previousVersions.toArray();
                return previousVersions[0].postTime;
            }
        },
        mergeAndSortPosts: function(sharedItems, parentPosts, commentPosts) {
            let combinedPosts = commentPosts.concat(parentPosts).concat(sharedItems);
            let that = this;
            let sortedList = combinedPosts.sort(function (a, b) {
                let aVal = a.socialPost != null ? that.extractSocialPostCreationTimestamp(a.socialPost)
                    : a.file.getFileProperties().created;
                let bVal = b.socialPost != null ? that.extractSocialPostCreationTimestamp(b.socialPost)
                    : b.file.getFileProperties().created;
                return bVal.compareTo(aVal);
            });
            let dedupedItems = [];
            sortedList.forEach(item => {
                let foundIndex = dedupedItems.findIndex(v => v.path === item.path);
                if (foundIndex == -1) {
                    dedupedItems.push(item);
                }
            });
            return dedupedItems;
        },
        extractChatUUIDFromPath: function(path) {
            let pathParts = path.split('/').filter(n => n.length > 0);
            return pathParts[pathParts.length -2];
        },
        extractChatOwner: function(chatUuid) {
            let withoutPrefix = chatUuid.substring(chatUuid.indexOf("$") +1);
            return withoutPrefix.substring(0,withoutPrefix.indexOf("$"));
        },
        extractChatAppName: function(entryAppName) {
            let isTemplateApp = entryAppName.indexOf("!") > 0;
            return isTemplateApp ? entryAppName.substring(0, entryAppName.indexOf("!")) : entryAppName;
        },
        extractChatApp: function(filePath) {
            let chatUuid = this.extractChatUUIDFromPath(filePath);
            if (chatUuid.startsWith("chat-")) {
                let prefix = chatUuid.substring(chatUuid.indexOf("-") + 1, chatUuid.indexOf("$"));
                return prefix;
            } else {
                return "chat";
            }
        },
        filterOutOwnChats: function(allPairs) {
            let remainingSharedItems = [];
            for(var i = 0; i < allPairs.length; i++) {
                let currentSharedItem = allPairs[i];
                if (currentSharedItem.left.path.includes("/.messaging/")) {
                    let uuid = this.extractChatUUIDFromPath(currentSharedItem.left.path);
                    let chatOwner = this.extractChatOwner(uuid);
                    if(chatOwner != this.context.username) {
                        remainingSharedItems.push(currentSharedItem);
                    }
                } else {
                    remainingSharedItems.push(currentSharedItem);
                }
            }
            return remainingSharedItems;
        },
        getChatAppTitle: function(chatId) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            this.messenger.getChat(chatId).thenApply(function(controller) {
                let obj = {} ;
                obj.title = controller.getTitle();
                obj.iconBase64 = controller.getGroupProperty("iconBase64");
                future.complete(obj);
            }).exceptionally(function(throwable) {
                console.log('Unable to get title of Chat. Error:' + throwable);
                future.complete(null);
            });
            return future;
        },
        buildTimeline: function(items) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            this.context.getFiles(peergos.client.JsUtil.asList(items)).thenApply(function(pairs) {
                let allPairs = pairs.toArray();
                that.messenger.listChats().thenApply(function(chats) {
                    that.knownChats = chats.toArray();
                    let remainingPairs = that.filterOutOwnChats(allPairs);
                    that.loadFiles(remainingPairs).thenApply(function(sharedItems) {
                        that.loadParentPosts(sharedItems).thenApply(function(parentPosts) {
                            that.loadCommentPosts(sharedItems.concat(parentPosts)).thenApply(function(commentPosts) {
                                let sortedList = that.mergeAndSortPosts(sharedItems, parentPosts, commentPosts);
                                that.loadMediaPosts(sortedList).thenApply(function(mediaPosts) {
                                    let entries = that.organiseEntries(sortedList, mediaPosts);
                                    let allTimelineEntries = that.populateTimeline(entries);
                                    future.complete(allTimelineEntries);
                                });
                            });
                        });
                    });
                });
            });
            return future;
        },
        refresh: function() {
            this.showSpinner = true;
            let lastSeenIndex = this.socialFeed.getLastSeenIndex();
            let that = this;
            this.retryOnConflict(() => this.socialFeed.update()).thenApply(function(updated) {
                that.socialFeed = updated;
                that.updateSocialFeedInstance(updated);
                that.retrieveUnSeen(lastSeenIndex, 100, []).thenApply(function(unseenItems) {
                    that.retrieveResults(that.pageEndIndex, lastSeenIndex, []).thenApply(function(additionalItems) {
                        let items = that.filterSharedItems(unseenItems.reverse().concat(additionalItems.reverse()));
                        // only now, as after a refresh that failed Show more adds to what is still listed
                        that.seenPosts = new Map();
                        that.entryTree = new that.Tree(that);
                        that.sharedItemsProcessedMap = new Map();
                        var numberOfEntries = items.length;
                        if (numberOfEntries == 0) {
                            that.data = [];
                            that.showSpinner = false;
                        } else {
                            that.buildTimeline(items).thenApply(function(timelineEntries) {
                                that.data = timelineEntries;
                                that.showSpinner = false;
                            });
                        }
                    }).exceptionally(function(throwable) {
                        that.showMessage(throwable.getMessage());
                        that.showSpinner = false;
                    });
                }).exceptionally(function(throwable) {
                    that.showMessage(throwable.getMessage());
                    that.showSpinner = false;
                });
            }).exceptionally(function(throwable) {
                that.showSpinner = false;
                that.showMessage(that.uriDecode(that.errText(throwable)));
            });
        },
    },
    watch: {
        // The app's service worker refuses a navigation it cannot place while a tile of
        // that app runs, which an app moving between its own pages would hit.
        openSandboxTileKey(key, previous) {
            if (previous != null)
                this.tileBudget.unblock(previous);
            if (key != null)
                this.tileBudget.block(key);
        },
    },
    computed: {
		...Vuex.mapState([
		    'quotaBytes',
		    'usageBytes',
            'context',
            'socialData',
            'path',
            "sandboxedApps",
		]),
		...Vuex.mapGetters([
			'isSecretLink',
			'getPath'
		]),
        friendnames: function() {
            return this.socialData.friends;
        },
        openSandboxTileKey: function() {
            return this.showAppSandbox ? 'app:' + this.sandboxAppName : null;
        },
    	followingnames: function() {
            return this.socialData.following;
        },
    	followernames: function() {
            return this.socialData.followers;
        },
        groups: function() {
	    return {groupsNameToUid: this.socialData.groupsNameToUid, groupsUidToName: this.socialData.groupsUidToName};
	},
    	blocks: function() {
            if (this.data == null || this.data.length == 0) {
                return [];
            }
            let blocks = [];
            let thread = [];
            let associatedMedia = {isMedia: true, mediaList: []};
            this.data.forEach(timelineEntry => {
                let isSharedItem = !timelineEntry.isMedia && timelineEntry.entry == null && timelineEntry.socialPost == null;
                if (isSharedItem || timelineEntry.isLastEntry) {
                    if (thread.length > 0) {
                        thread.push(associatedMedia);
                        blocks.push(thread);
                        thread = [];
                    }
                    thread.push(timelineEntry);
                    associatedMedia = {isMedia: true, mediaList: []};
                } else {
                    if (!timelineEntry.isMedia) {
                        if (timelineEntry.indent == 1 && thread.length > 0) {
                            thread.push(associatedMedia);
                            blocks.push(thread);
                            thread = [];
                            associatedMedia = {isMedia: true, mediaList: []};
                            thread.push(timelineEntry);
                        } else {
                            if (associatedMedia.mediaList.length > 0) {
                                thread.push(associatedMedia);
                                associatedMedia = {isMedia: true, mediaList: []};
                            }
                            thread.push(timelineEntry);
                        }
                    } else {
                        associatedMedia.indent = timelineEntry.indent;
                        associatedMedia.mediaList.push(timelineEntry);
                    }
                }
            });
            if (thread.length > 0) {
                thread.push(associatedMedia);
                blocks.push(thread);
            }
            return blocks;
        }
    }
}
</script>

<style>
/* The feed on the surfaces the other views use: the page is .pg-view, each entry a card like
   the sync and mount views' cards, the actions .pg-btn and the empty states .pg-empty. Only
   the look changes - what the feed loads, and every action on it, is what it always was. */
.newsfeed-bar {
	display: flex;
	align-items: center;
	justify-content: flex-end;
	gap: 10px;
	flex: none;
	height: 56px;
	padding: 0 32px;
}

@media screen and (max-width: 1024px) {
	.newsfeed-bar {
		padding: 0 16px;
	}
}

/* a feed reads best as one column of a comfortable measure, whatever the window's width */
.newsfeed-view main.newsfeed__container {
	max-width: 760px;
	padding-top: 8px;
}

.newsfeed__column {
	flex-grow: 1;
}

/* the menus float by what opened them, rather than taking a place in the feed */
.newsfeed-view #editMenu,
.newsfeed-view #friendMenu,
.newsfeed-view #appMenu {
	position: fixed;
	z-index: 30;
}

/* it takes focus to know when to close, and rings for a keyboard only, as the drive's does */
.newsfeed-view .pg-menu:focus {
	outline: none;
}

.newsfeed-view .pg-menu:focus-visible {
	outline: 2px solid var(--pg-focus);
	outline-offset: 2px;
}

.feed {
	display: flex;
	flex-direction: column;
	gap: 14px;
}

.feed__end {
	text-align: center;
	padding: 8px 0;
}

.feed__more {
	display: flex;
	justify-content: center;
	margin: 16px 0;
}

.feed-card {
	display: flex;
	flex-direction: column;
	gap: 12px;
	padding: 16px 18px;
	color: var(--color);
	background-color: var(--bg);
	border: 1px solid var(--border-color);
	border-radius: var(--radius-container);
	box-shadow: var(--pg-shadow);
}

.feed-thread {
	display: flex;
	flex-direction: column;
	gap: 12px;
}

/* who, what and when: the avatar, then the words, which wrap on a phone under themselves
   rather than under the avatar, then the post's menu at the end of the line */
.feed-meta {
	display: flex;
	align-items: center;
	gap: 8px;
	font-size: var(--text-small);
	color: var(--pg-muted);
}

.feed-meta--wrap {
	flex-wrap: wrap;
	gap: 6px 8px;
}

.feed-meta__text {
	display: flex;
	flex-wrap: wrap;
	align-items: baseline;
	gap: 2px 6px;
	flex: 1 1 auto;
	min-width: 0;
}

.feed-avatar-link {
	display: inline-flex;
	align-items: center;
	gap: 8px;
	color: var(--color);
	cursor: pointer;
	text-decoration: none;
}

.feed-avatar {
	display: inline-flex;
	align-items: center;
	justify-content: center;
	flex: none;
	width: 32px;
	height: 32px;
	border-radius: 50%;
	font-size: 14px;
	font-weight: var(--bold);
	color: var(--pg-on-ok);
	background-color: var(--pg-tint-ok);
}

.feed-author {
	font-weight: var(--bold);
	color: var(--color);
}

/* inline with the words, but the height of something to tap; the margin gives the extra back */
.feed-link {
	display: inline-flex;
	align-items: center;
	min-height: 32px;
	margin: -6px 0;
	color: var(--pg-link);
	cursor: pointer;
	overflow-wrap: anywhere;
}

/* a long file name takes two lines, with the whole of it on hover, as the shared view keeps
   its names to one; a tap opens the file, so it has nothing to expand */
.feed-link__name {
	display: -webkit-box;
	-webkit-box-orient: vertical;
	-webkit-line-clamp: 2;
	overflow: hidden;
	overflow-wrap: anywhere;
}

/* hover only where something can hover: on a touch screen it sticks after the tap */
@media (hover: hover) {
	.feed-link:hover {
		text-decoration: underline;
	}

	.feed-post__more:hover {
		background-color: var(--pg-surface-2);
		color: var(--color);
	}

	.feed-action:not(:disabled):hover {
		color: var(--color);
	}
}

/* the menu of one's own post: a control a finger and a keyboard can use, where the old one
   was a 16px icon a click alone reached */
.feed-post__more {
	display: flex;
	align-items: center;
	justify-content: center;
	flex: none;
	width: 36px;
	height: 36px;
	margin: -6px -6px -6px 0;
	padding: 0;
	border: 0;
	border-radius: 50%;
	background-color: transparent;
	color: var(--pg-muted);
	cursor: pointer;
}

.feed-post__more:focus-visible {
	outline: 2px solid var(--pg-focus);
	outline-offset: 2px;
}

.feed-post__more svg {
	width: 18px;
	height: 18px;
}

.feed-post {
	display: flex;
	flex-direction: column;
	gap: 8px;
}

/* a reply hangs off a thread line, as well as its indent */
.feed-post--reply {
	padding-left: 12px;
	border-left: 2px solid var(--border-color);
}

.post-content {
	margin: 0;
	white-space: pre-wrap;
	font-size: 15px;
	line-height: 1.5;
	overflow-wrap: anywhere;
}

.feed-preview {
	display: flex;
	align-items: center;
	gap: 12px;
}

/* the picture's own box, so a mark can sit in its corner rather than in the row's */
.feed-preview__frame {
	position: relative;
	display: flex;
}

.feed-preview__thumb {
	max-width: 100%;
	max-height: 240px;
	border-radius: var(--radius-field);
	cursor: pointer;
}

.feed-media {
	display: flex;
	flex-wrap: wrap;
	gap: 8px;
}

.feed-media__item {
	position: relative;
}

/* where the drive's grid puts it, at the same size */
.feed-mark {
	position: absolute;
	top: 8px;
	right: 8px;
	width: 26px;
	height: 26px;
}

.feed-media__item img {
	display: block;
	max-width: 160px;
	max-height: 160px;
	border-radius: var(--radius-field);
	cursor: pointer;
}

.newsfeed-view .card__icon {
	width: 64px;
	height: 64px;
	color: var(--pg-muted);
	cursor: pointer;
}

.feed-actions {
	display: flex;
	gap: 6px;
}

.feed-action {
	gap: 6px;
	margin-left: -12px;
	color: var(--pg-muted);
}

.newsfeed-view .profile-thumbnail {
	width: 32px;
	height: 32px;
	border-radius: 50%;
	object-fit: cover;
}

@media (max-width: 600px) {
	.feed-card {
		padding: 14px;
	}
}

/* https://stackoverflow.com/a/20217870 */
.imageRotate{
    -moz-animation: spinVertical 1.5s infinite linear;
    -o-animation: spinVertical 1.5s infinite linear;
    -webkit-animation: spinVertical 1.5s infinite linear;
    animation: spinVertical 1.5s infinite linear;
}

@-moz-keyframes spinVertical {
    0% {
        -moz-transform: rotateZ(0deg);
    }

    100% {
        -moz-transform: rotateZ(360deg);
    }
}

@keyframes spinVertical {
	0% {
        transform: rotateZ(0deg);
	}
    100% {
        transform: rotateZ(360deg);
    }
}


@-ms-keyframes spinVertical {
	0% {
        -ms-transform: rotateZ(0deg);
	}
    100% {
        -ms-transform: rotateZ(360deg);
    }
}

@-o-keyframes spinVertical {
	0% {
        -o-transform: rotateZ(0deg);
	}
	100% {
        -o-transform: rotateZ(360deg);
	}
}

@-webkit-keyframes spinVertical {
	0% {
        -webkit-transform: rotateZ(0deg);
	}
	100% {
        -webkit-transform: rotateZ(360deg);
	}
}

.refresh-icon {
    height: 20px;
    width: 20px;
}

.inline-svg {
    height: 16px;
    width: 16px;
    fill: currentColor;
}

</style>
