<template>
  <article class="drive-view" role="main" :class="{ 'drive-view--selecting': selectionBarShown }">
    <input
      type="file"
      id="uploadFileInput"
      @change="uploadFiles"
      style="display: none"
      multiple
    />
    <input
      type="file"
      id="uploadDirectoriesInput"
      @change="uploadFiles"
      style="display: none"
      multiple
      directory
      mozDirectory
      webkitDirectory
    />

    <!-- a move or an upload that asks something holds the lock a friend's folder may wait for, so it is answered first -->
    <Spinner v-if="showSpinner || (opening && ! showConfirm && ! showReplace)" :message="spinnerMessage"></Spinner>

    <a id="downloadAnchor" style="display: none"></a>

    <AppHeader>
      <template #primary>
        <h1>{{ translate("APPNAV.DRIVE") }}</h1>
      </template>
    </AppHeader>

    <DriveHeader
      :gridView="isGrid"
      :isWritable="isWritable || canEditArchive"
      :isArchive="archive != null"
      :canPaste="isPasteOptionAvailable"
      :path="path"
      :sortBy="sortBy"
      :normalSortOrder="normalSortOrder"
      @sortBy="setSortProperty"
      @toggleSortOrder="toggleSortOrder"
      @switchView="switchView()"
      @goBackToLevel="goBackToLevel($event)"
      @askMkdir="askMkdir()"
      @createFile="createBlankFile()"
      @createImageFile="createBlankImageFile()"
      @newApp="createNewApp()"
      @search="openSearch(false)"
      @paste="pasteToFolder($event)"
    />
    <p v-if="sharedFolderFree != null" class="drive-shared-space">
      {{ translate("DRIVE.SHARED.SPACE.FREE").replace("$SPACE", sharedFolderFreeText) }}
    </p>

    <AppPrompt
      v-if="showPrompt"
      @hide-prompt="closePrompt()"
      :message="prompt_message"
      :placeholder="prompt_placeholder"
      :max_input_size="prompt_max_input_size"
      :value="prompt_value"
      :consumer_func="prompt_consumer_func"
      :action="prompt_action"
    />

    <NewImageFilePrompt
      v-if="showNewImageFilePrompt"
      @hide-prompt="closeNewImageFilePrompt()"
      :consumer_func="prompt_consumer_func"
    />

    <Choice
      v-if="showAppChoice"
      v-on:hide-choice="showAppChoice = false"
      :choice_message="translate('DRIVE.OPEN_WITH')"
      :choice_body="appChoiceFilename"
      :choice_options="appChoiceOptions.map(a => a.contextMenuText)"
      :choice_remember="translate('DRIVE.ALWAYS_USE_APP')"
      :choice_consumer_func="appChoiceConsumer"
    />

    <NewAppPrompt
      v-if="showNewAppPrompt"
      @hide-prompt="closeNewAppPrompt()"
      :consumer_func="prompt_new_app_func"
    />
    <FolderProperties
      v-if="showFolderProperties"
      v-on:hide-folder-properties-view="showFolderProperties = false"
      :folder_properties="folder_properties"
    >
    </FolderProperties>
    <FileDetails
      v-if="detailsFile != null"
      :file="detailsFile"
      v-on:hide-file-details="detailsFile = null"
    />

    <transition name="fade" mode="out-in" appear>
    <DriveSelected ref="selectionBar" v-if="selectionBarShown" :totalFiles="files.length" :selectedFiles="selectedFiles" @selectAllOrNone="selectAllOrNone()">
      <li id="copy" v-if="allowCopy" @keyup.enter="copyMultiSelect()" @click="copyMultiSelect()">{{ translate("DRIVE.COPY") }}</li>
      <li id="cut" v-if="isWritable" @keyup.enter="cutMultiSelect()" @click="cutMultiSelect()">{{ translate("DRIVE.CUT") }}</li>
      <li id="download" @keyup.enter="downloadAllMultiSelect()" @click="downloadAllMultiSelect()">{{ translate("DRIVE.DOWNLOAD") }}</li>
      <li id="secret-link" v-if="allowSecretLinkMultiSelect" @keyup.enter="createSecretLinkMultiSelect()" @click="createSecretLinkMultiSelect()">{{ translate("DRIVE.SHARE.LINK") }}</li>
      <li id="zip" @keyup.enter="zipAndDownloadMultiSelect()" @click="zipAndDownloadMultiSelect()">{{ translate("DRIVE.ZIP") }}</li>
      <li id="create-thumbnail" v-if="isWritable" @keyup.enter="createThumbnailMultiSelect()" @click="createThumbnailMultiSelect()">{{ translate("DRIVE.THUMB") }}</li>
      <li id="deselect" @keyup.enter="selectedFiles = []" @click="selectedFiles = []">
        {{ translate("DRIVE.DESELECT") }}
      </li>
      <li class="divider" v-if="isWritable || canEditArchive" aria-hidden="true"></li>
      <li id="trash-files" v-if="canTrashHere" @keyup.enter="trashFilesMultiSelect()" @click="trashFilesMultiSelect()">{{ translate("DRIVE.TRASH") }}</li>
      <li id="delete" class="is-danger" v-if="isWritable || canEditArchive" @keyup.enter="deleteFilesMultiSelect()" @click="deleteFilesMultiSelect()">{{ translate(canTrashHere ? "DRIVE.DELETE.FOREVER" : "DRIVE.DELETE") }}</li>
    </DriveSelected>
    </transition>
    <transition name="drop">
      <DriveMenu ref="drivePasteMenu" v-if="viewPasteMenu" @closeMenu="closePasteMenu()">
        <li id="paste-files" @keyup.enter="pasteMultiSelect" @click="pasteMultiSelect">
          {{ translate("DRIVE.PASTE") }}
        </li>
      </DriveMenu>
    </transition>

    <div
      id="dnd"
      @pointerdown.capture="menuAtPress = viewMenu || viewPasteMenu"
      @drop="dndDrop($event)"
      @dragover.prevent
      @mousedown="onPress"
      @contextmenu="onContextMenu"
      @click.capture="onFileClick"
      @click="clearSelectionOnEmptySpace($event)"
      :class="{ not_owner: isNotMe, dnd: 'dnd' }"
    >
      <transition name="drive-swap" mode="out-in" appear>
        <div class="drive-content" :key="isGrid ? 'grid' : 'list'">
          <DriveGrid v-if="isGrid" appear :class="{ 'drive-grid--empty': isEmptyWritableFolder }">
            <DriveGridCard
              v-for="(file, index) in sortedFiles"
              :shared="shareKinds[file.getFileProperties().name]"
              :key="file.getFileProperties().name"
              :filename="file.getFileProperties().name"
              :src="getThumbnailURL(file)"
              :type="file.getFileProperties().getType()"
              @click="openOrSelect(file, $event)"
              @openMenu="openMenu(file)"
              :dragstartFunc="dragStart"
              :dropFunc="drop"
              :file="file"
              :itemIndex="index"
              :selected="isMarked(file)"
              :menuOpen="menuTarget === file"
              :selecting="picking"
              :menuStandsDown="menuStandsDown"
              @toggleSelection="toggleSelection(file)"
            />
          </DriveGrid>

          <DriveTable
            v-else
            :files="sortedFiles"
            :selectedFiles="pickedFiles"
            :menuTarget="menuTarget"
            :menuStandsDown="menuStandsDown"
            @toggleSelection="toggleSelection"
            :sortBy="sortBy"
            :normalSortOrder="normalSortOrder"
            :shareKinds="shareKinds"
            @sortBy="setSortBy"
            @openMenu="openMenu"
            @navigateDrive="openOrSelect"
            :dragstartFunc="dragStart"
            :dropFunc="drop"
          />

          <!-- opening an empty folder swaps no view, so the target arrives on its own -->
          <transition name="drive-swap">
            <DriveGridDrop v-if="isEmptyWritableFolder"></DriveGridDrop>
          </transition>
        </div>
      </transition>
      <div ref="box" class="drive-box" hidden></div>
    </div>

    <transition name="drop">
      <DriveMenu ref="driveMenu" v-if="viewMenu" @closeMenu="closeMenu()">
        <li
          id="gallery"
          v-if="canOpen && !isMarkup && !isHTML && !hexViewerAlternativeAvailable && (archive == null || canViewArchiveEntry)"
          @keyup.enter="viewFile()"
          @click="viewFile()"
        >
          {{ translate("DRIVE.VIEW") }}
        </li>
        <li
          id="view-markup"
          v-if="isMarkup"
          @keyup.enter="viewFile()"
          @click="viewFile()"
        >
          {{ translate("DRIVE.VIEW") }}
        </li>
        <li
          id="edit-markup"
          v-if="isMarkup"
          @keyup.enter="editFile()"
          @click="editFile()"
        >
          {{ translate("DRIVE.EDIT") }}
        </li>
        <li
          id="view-html"
          v-if="isHTML && isHTMLViewable"
          @keyup.enter="viewFile()"
          @click="viewFile()"
        >
          {{ translate("DRIVE.VIEW") }}
        </li>
        <li id="edit-html" v-if="isHTML" @keyup.enter="editFile()" @click="editFile()">
          {{ translate("DRIVE.EDIT") }}
        </li>
        <li
          id="open-in-app"
          v-for="app in availableApps"
          v-on:keyup.enter="appOpen(app.name)"
          v-on:click="appOpen(app.name)"
        >
          {{ app.contextMenuText }}
        </li>
        <li
          id="download-folder"
          v-if="canOpen"
          @keyup.enter="downloadAll"
          @click="downloadAll"
        >
          {{ translate("DRIVE.DOWNLOAD") }}
        </li>
        <li
          id="make-available-offline"
          v-if="allowMakeAvailableOffline && offlinePinned === false"
          @keyup.enter="makeAvailableOffline"
          @click="makeAvailableOffline"
        >
          {{ translate("DRIVE.KEEP.OFFLINE") }}
        </li>
        <li
          id="remove-offline-access"
          v-if="allowMakeAvailableOffline && offlinePinned === true"
          @keyup.enter="removeOfflineAccess"
          @click="removeOfflineAccess"
        >
          {{ translate("DRIVE.KEEP.OFFLINE.REMOVE") }}
        </li>
        <li id="rename-file" v-if="isWritable || canEditArchive" @keyup.enter="rename" @click="rename">
          {{ translate("DRIVE.RENAME") }}
        </li>
        <li id="select-file" @keyup.enter="selectFromMenu" @click="selectFromMenu">
          {{ translate("DRIVE.SELECT") }}
        </li>
        <li id="copy-file" v-if="allowCopy" @keyup.enter="copy" @click="copy">{{ translate("DRIVE.COPY") }}</li>
        <li id="cut-file" v-if="isWritable" @keyup.enter="cut" @click="cut">{{ translate("DRIVE.CUT") }}</li>
        <li id="paste-file" v-if="isPasteAvailable" @keyup.enter="paste" @click="paste">
          {{ translate("DRIVE.PASTE") }}
        </li>
        <li
          id="share-file"
          v-if="allowShare"
          @keyup.enter="showShareWith"
          @click="showShareWith"
        >
          {{ translate("DRIVE.SHARE") }}
        </li>
        <li
          id="zip-folder"
          v-if="allowDownloadFolder"
          @keyup.enter="zipAndDownload"
          @click="zipAndDownload"
        >
          {{ translate("DRIVE.DOWNLOAD.ZIP") }}
        </li>
        <li
          id="create-thumbnail"
          v-if="isWritable && canCreateThumbnail"
          @keyup.enter="createThumbnail"
          @click="createThumbnail"
        >
          {{ translate("DRIVE.THUMB") }}
        </li>
        <li
          id="folder-props"
          v-if="allowViewFolderProperties"
          @keyup.enter="viewFolderProperties"
          @click="viewFolderProperties"
        >
          {{ translate("DRIVE.PROPS") }}
        </li>
        <li
          id="file-details"
          v-if="allowViewFileDetails"
          @keyup.enter="viewFileDetails"
          @click="viewFileDetails"
        >
          {{ translate("DRIVE.DETAILS") }}
        </li>
        <li
          id="add-to-launcher"
          v-if="allowAddingToLauncher"
          @keyup.enter="addToLauncher"
          @click="addToLauncher"
        >
          {{ translate("DRIVE.ADD.LAUNCH") }}
        </li>
        <li id="app-run" v-if="isInstallable && archive == null" @keyup.enter="runApp()" @click="runApp()">
          {{ translate("DRIVE.RUN") }}
        </li>
        <li
          id="app-install"
          v-if="isInstallable"
          @keyup.enter="installApp()"
          @click="installApp()"
        >
          {{ translate("DRIVE.INSTALL") }}
        </li>
        <li class="divider" v-if="isWritable || canEditArchive" aria-hidden="true"></li>
        <li id="trash-file" v-if="canTrashHere" @keyup.enter="trashFile" @click="trashFile">
          {{ translate("DRIVE.TRASH") }}
        </li>
        <li
          id="delete-file"
          class="is-danger"
          v-if="isWritable || canEditArchive"
          @keyup.enter="deleteFile"
          @click="deleteFile"
        >
          {{ translate(canTrashHere ? "DRIVE.DELETE.FOREVER" : "DRIVE.DELETE") }}
        </li>
      </DriveMenu>
    </transition>

    <Gallery
      v-if="showGallery && viewerFile"
      @hide-gallery="back()"
      :files="sortedFiles"
      :initial-file-name="appArgs.filename"
      :can-download="true"
      :can-share="allowShare"
      :can-show-details="archive == null"
      @download="withFile($event, downloadAll)"
      @share="withFile($event, showShareWith)"
      @details="withFile($event, viewFileDetails)"
    >
    </Gallery>

    <Hex
      v-if="showHexViewer && viewerFile"
      v-on:hide-hex-viewer="back()"
      :file="viewerFile"
      :context="context"
    >
    </Hex>
    <Pdf
      v-if="showPdfViewer && viewerFile"
      v-on:hide-pdf-viewer="back()"
      v-on:update-refresh="forceUpdate++"
      :file="viewerFile"
      :context="context"
    >
    </Pdf>
    <CodeEditor
      ref="codeEditor"
      v-if="showCodeEditor && viewerFile"
      v-on:hide-code-editor="back()"
      v-on:update-refresh="forceUpdate++"
      :file="viewerFile"
      :context="context"
    >
    </CodeEditor>
    <Markup
      v-if="showMarkupViewer"
      v-on:hide-markup-viewer="showDrive()"
      :propAppArgs="appArgs"
      :archiveResolver="archiveFileAt"
    >
    </Markup>
    <Identity
      v-if="showIdentityProof && viewerFile"
      v-on:hide-identity-proof="back()"
      :file="viewerFile"
      :context="context"
    >
    </Identity>

    <Share
      v-if="showShare"
      v-on:hide-share-with="closeShare"
      v-on:update-shared-refresh="forceSharedRefreshWithUpdate++"
      v-on:update-files="forceUpdate++"
      :data="sharedWithData"
      :fromApp="fromApp"
      :displayName="displayName"
      :allowReadWriteSharing="allowReadWriteSharing"
      :allowCreateSecretLink="allowCreateSecretLink"
      :files="filesToShare"
      :path="pathToFile"
      :currentDir="currentDir"
      :messages="messages"
    >
    </Share>
    <SecretLink
      v-if="showSecretLinkMultiSelect"
      v-on:hide-modal="closeSecretLinkMultiSelect"
      :title="translate('DRIVE.SHARE.LINK')"
      :link="secretLinkMultiSelect"
      :host="secretLinkHost"
      :existingProps="null"
      :username="context.username"
    />
    <Search
      v-if="showSearch"
      v-on:hide-search="closeSearch"
      :path="searchPath"
      :navigateToAction="navigateToAction"
    >
    </Search>
    <AppRunner
      v-if="showAppRunner"
      v-on:hide-app-run="closeAppRunner"
      :appPropsFile="selectedFiles[0]"
    >
    </AppRunner>
    <AppInstall
      v-if="showAppInstallation"
      v-on:hide-app-installation="closeAppInstallation"
      :appInstallSuccessFunc="appInstallSuccess"
      :appPropsFile="selectedFiles[0]"
      :installFolder="getPath"
      :appArchive="archive"
    >
    </AppInstall>
    <AppSandbox
      v-if="showAppSandbox"
      v-on:hide-app-sandbox="closeAppSandbox(true)"
      v-on:close-app-sandbox="closeAppSandbox(false)"
      v-on:refresh="forceSharedRefreshWithUpdate++"
      :sandboxAppName="sandboxAppName"
      :currentFile="currentFile"
      :currentPath="currentPath"
      :currentProps="appSandboxProps"
      :htmlAnchor="htmlAnchor"
      :archiveResolver="archiveFileAt"
    >
    </AppSandbox>
    <Replace
      v-if="showReplace"
      v-on:hide-replace="showReplace = false"
      :replace_message="replace_message"
      :replace_body="replace_body"
      :consumer_cancel_func="replace_consumer_cancel_func"
      :consumer_func="replace_consumer_func"
      :showApplyAll="replace_showApplyAll"
    >
    </Replace>
    <Warning
      v-if="showWarning"
      v-on:hide-warning="closeWarning"
      :warning_message="warning_message"
      :warning_body="warning_body"
      :consumer_func="warning_consumer_func"
    >
    </Warning>
    <Error
      v-if="showError"
      @hide-error="showError = false"
      :title="errorTitle"
      :body="errorBody"
      :messageId="messageId"
    >
    </Error>
    <Confirm
      v-if="showConfirm"
      v-on:hide-confirm="confirmHidden()"
      :confirm_message="confirm_message"
      :confirm_body="confirm_body"
      :consumer_cancel_func="confirm_consumer_cancel_func"
      :consumer_func="confirm_consumer_func"
    >
    </Confirm>
  </article>
</template>

<script>
const callbacks = require("../mixins/callbacks/index.js");

const AppHeader = require("../components/AppHeader.vue");
const AppInstall = require("../components/sandbox/AppInstall.vue");
const AppRunner = require("../components/sandbox/AppRunner.vue");
const AppSandbox = require("../components/sandbox/AppSandbox.vue");
const CodeEditor = require("../components/code-editor/CodeEditor.vue");
const Confirm = require("../components/confirm/Confirm.vue");
const DriveHeader = require("../components/drive/DriveHeader.vue");
const DriveGrid = require("../components/drive/DriveGrid.vue");
const DriveGridCard = require("../components/drive/DriveGridCard.vue");
const DriveGridDrop = require("../components/drive/DriveGridDrop.vue");
const DriveTable = require("../components/drive/DriveTable.vue");
const Error = require("../components/error/Error.vue");
const Gallery = require("../components/drive/DriveGallery.vue");
const Identity = require("../components/identity-proof-viewer.vue");
const Share = require("../components/drive/DriveShare.vue");
const SecretLink = require("../components/drive/SecretLink.vue");
const Search = require("../components/Search.vue");
const Markup = require("../components/viewers/Markup.vue");
const Hex = require("../components/viewers/Hex.vue");
const ProgressBar = require("../components/drive/ProgressBar.vue");
const ToastAction = require("../components/toast/ToastAction.vue");
const DriveMenu = require("../components/drive/DriveMenu.vue");
const DriveSelected = require("../components/drive/DriveSelected.vue");

const AppPrompt = require("../components/prompt/AppPrompt.vue");
const NewImageFilePrompt = require("../components/NewImageFilePrompt.vue");
const NewAppPrompt = require("../components/sandbox/new-app/NewAppPrompt.vue");
const Choice = require("../components/choice/Choice.vue");
const FolderProperties = require("../components/FolderProperties.vue");
const FileDetails = require("../components/FileDetails.vue");
const Pdf = require("../components/pdf/PDF.vue");
const Replace = require("../components/replace/Replace.vue");
const Spinner = require("../components/spinner/Spinner.vue");
const offlineMixin = require("../mixins/offline/index.js");
const UriDecoder = require("../mixins/uridecoder/index.js");
const localServer = require("../mixins/localserver/index.js");
const loopback = require("../mixins/loopback/index.js");
const Warning = require('../components/Warning.vue');

const helpers = require("../mixins/storage/index.js");
const transfers = require("../mixins/transfers/index.js");
const downloaderMixins = require("../mixins/downloader/index.js");
const zipMixin = require("../mixins/zip/index.js");
const archiveMixin = require("../mixins/archive/index.js");
const i18n = require("../i18n/index.js");

const router = require("../mixins/router/index.js");
const launcherMixin = require("../mixins/launcher/index.js");
const sandboxMixin = require("../mixins/sandbox/index.js");
const errorsMixin = require("../mixins/errors/index.js");
const loginReads = require("../mixins/login-reads/index.js");
const trashMixin = require("../mixins/trash/index.js");
const driveSelection = require("../mixins/driveselection/index.js");

module.exports = {
	components: {
	    AppHeader,
	    AppInstall,
	    AppRunner,
	    AppSandbox,
	    CodeEditor,
	    Confirm,
		DriveHeader,
		DriveGrid,
		DriveGridCard,
		DriveGridDrop,
		DriveTable,
		DriveMenu,
        DriveSelected,
		Error,
		AppPrompt,
		NewImageFilePrompt,
		NewAppPrompt,
		Choice,
		FolderProperties,
		FileDetails,
		ProgressBar,
		Gallery,
		Identity,
		Share,
		SecretLink,
		Search,
		Markup,
		Hex,
		Pdf,
		Replace,
		Spinner,
		Warning
	},
	data() {
		return {
			isGrid: true,
			// Whether the user is picking files, which is not the same as selectedFiles being
			// non-empty: openMenu borrows that list to say which file its actions apply to.
			// Only a deliberate pick puts the drive in selection mode.
			picking: false,
			// Whether a file's menu, or a folder's paste menu, was open when the press now ending began:
			// that press closed it, and a click that closes a menu does nothing else.
			menuAtPress: false,
			// path: [],
            searchPath: null,
			currentDir: null,
			files: [],
			// the folder in the path has yet to answer: these two are still those of the one before it
			opening: false,
			sortBy: "name",
			normalSortOrder: true,
			clipboard: {},
			// Declared so it is reactive, as the single-file clipboard beside it already is.
			// Cutting a selection has to reach what reads it - the paste entry in a folder's
			// menu, and whether that menu is offered at all - and an undeclared property on
			// the instance is invisible to Vue, so those answers never refreshed.
			clipboardMultiSelect: null,
			// What a drag in progress carries. Not the clipboard: a drag is not a Cut, and one
			// that lands nowhere must neither leave a Paste behind nor replace what was cut.
			dragged: null,
			selectedFiles: [],
			viewerFile: null,
			url: null,
			viewMenu: false,
			viewPasteMenu: false,
			showShare: false,
			showSecretLinkMultiSelect: false,
			secretLinkMultiSelect: null,
			secretLinkHost: "",
			sharedWithState: null,
			sharedWithData: {
				"edit_shared_with_users": [],
				"read_shared_with_users": []
			},
			forceSharedRefreshWithUpdate: 0,

                        appArgs: {},

			showAdmin: false,
			showGallery: false,
			showIdentityProof: false,
			showSocial: false,
			showSearch: false,
			showHexViewer: false,
			showCodeEditor: false,
			showMarkupViewer: false,
			showPdfViewer: false,
			showTextViewer: false,
			showPassword: false,
			showAccount: false,
			showRequestSpace: false,
			showBuySpace: false,
			paymentProperties: {
				isPaid() { return false; }
			},
			showFeedbackForm: false,
			admindata: { pending: [] },
			messages: [],
			messageId: null,
			messageMonitors: [],
			conversationMonitors: [],
			clipboardAction: "",
			forceUpdate: 0,
			externalChange: 0,

			prompt_message: '',
			prompt_placeholder: '',
			prompt_max_input_size: null,
			prompt_value: '',
			prompt_consumer_func: () => { },
			prompt_new_app_func: (name, permissions) => { },
			prompt_action: 'ok',
			showPrompt: false,
			showNewImageFilePrompt: false,
			showNewAppPrompt: false,
			showAppChoice: false,
			appChoiceFilename: '',
			appChoiceOptions: [],
			appChoiceConsumer: (index, remember) => { },
            showFolderProperties: false,
            // what Properties shows, filled in while it counts
            folder_properties: null,
            // its own, as a listing that arrives meanwhile empties the selection
            detailsFile: null,
            showAppInstallation: false,
            showAppRunner: false,
            showAppSandbox: false,
            sandboxAppName: '',
            appSandboxProps: null,
            // whether the file the menu is open on is kept offline, null until the local server says
            offlinePinned: null,
			showSelect: false,
			showWarning: false,
			showReplace: false,
			warning_message: "",
			warning_body: "",
			warning_consumer_func: () => { },
			replace_message: "",
			replace_body: "",
			replace_consumer_cancel_func: (applyToAll) => { },
			replace_consumer_func: (applyToAll) => { },
			replace_showApplyAll: false,
			errorTitle: '',
			errorBody: '',
			showError: false,
            showConfirm: false,
            confirm_message: "",
            confirm_body: "",
            confirm_consumer_cancel_func: () => {},
            confirm_consumer_func: () => {},
            confirm_on_hide: null,
			showSpinner: true,
			spinnerMessage: '',
			onUpdateCompletion: [], // methods to invoke when current dir is next refreshed
            dblClickDelay: 700,
            clicks: 0,
            clickTimer: null,
            clickedFilename: null,
            uploadProgressQueue: { entries:[]},
            executingUploadProgressCommands: false,
            sharedFolderFree: null,
            progressBarUpdateFrequency: 15,
            zipAndDownloadFoldersCount: 0,
            htmlAnchor: "",
            previouslyOpenedApp: {path: '', filename: '', app: ''},
            disallowedFilenames: new Map(),
		};
	},
	mixins:[downloaderMixins, router, zipMixin, archiveMixin, launcherMixin, i18n, sandboxMixin, errorsMixin, offlineMixin, UriDecoder, localServer, trashMixin, driveSelection],
        mounted: function() {
                        let grid = localStorage.getItem("isGrid");
                        if (grid != null)
                            this.isGrid = "true" === grid;
                        let sort = localStorage.getItem("sortBy");
                        if (sort != null)
                            this.sortBy = sort;
                        let order = localStorage.getItem("normalSortOrder");
                        if (order != null)
                            this.normalSortOrder = "true" === order;
        },
	computed: {
		...Vuex.mapState([
			'quotaBytes',
			'usageBytes',
			'context',
			'mirrorBatId',
			'download',
			'open',
			'initPath',
			'isLoggedIn',
			'path',
            "sandboxedApps",
            "shortcuts"
		]),
		...Vuex.mapGetters([
			'isSecretLink',
			'getPath'
		]),

        // What the list view is shown as picked - the same answer isMarked gives the grid,
        // as a list. Handing it the menu's borrowed file would tick that row's box and, worse,
        // fold the file into the next pick the list emits: the list builds its selection as a
        // whole array rather than a file at a time, so there is no toggleSelection to catch it.
        pickedFiles() {
            return this.picking ? this.selectedFiles : [];
        },

        sharedFolderFreeText() {
            return helpers.convertBytesToHumanReadable('' + this.sharedFolderFree);
        },

        // The file whose menu is open, which borrows selectedFiles to say what its actions apply
        // to. It is marked apart from a pick: a tick would promise a selection that the next pick
        // throws away.
        menuTarget() {
            return this.viewMenu && ! this.picking && this.selectedFiles.length == 1 ?
                this.selectedFiles[0] : null;
        },

        // The selection bar is up. Read in two places, and they have to agree: the list's
        // sticky header is pushed down to clear the bar, and a header that clears a bar which
        // is not there - or sits under one that is - is the visible half of getting it wrong.
        selectionBarShown() {
            return this.barWhileBoxing != null ? this.barWhileBoxing : this.picking && this.selectedFiles.length > 0;
        },

        // an empty folder you can write to: the one place the drop target belongs,
        // in either view
        isEmptyWritableFolder() {
            return this.getPath.length > 1
                && this.sortedFiles.length == 0
                && this.currentDir != null
                && this.currentDir.isWritable();
        },

        shareKinds() {
            const kinds = {};
            if (this.sharedWithState == null)
                return kinds;
            for (const file of this.files) {
                const name = file.getFileProperties().name;
                kinds[name] = this.shareKind(file);
            }
            return kinds;
        },

        sortedFiles() {
			if (this.files == null) {
				return [];
			}
			var sortBy = this.sortBy;
			var reverseOrder = !this.normalSortOrder;
			var that = this;

			return this.files.slice(0).sort(function (a, b) {
				var aVal, bVal;
				if (sortBy == null)
					return 0;
				if (sortBy == "name") {
					aVal = a.getFileProperties().name;
					bVal = b.getFileProperties().name;
				} else if (sortBy == "size") {
					aVal = that.getFileSize(a.getFileProperties());
					bVal = that.getFileSize(b.getFileProperties());
				} else if (sortBy == "modified") {
					aVal = a.getFileProperties().modified;
					bVal = b.getFileProperties().modified;
                } else if (sortBy == "created") {
                    aVal = a.getFileProperties().created;
                    bVal = b.getFileProperties().created;
				} else if (sortBy == "type") {
					aVal = a.isDirectory();
					bVal = b.isDirectory();
				} else
					throw "Unknown sort type " + sortBy;
				if (reverseOrder) {
					var tmp = aVal;
					aVal = bVal;
					bVal = tmp;
					tmp = a;
					a = b;
					b = tmp;
				}

				if (a.isDirectory() !== b.isDirectory()) {
					return a.isDirectory() ? -1 : 1;
				} else {
					if (sortBy == "name") {
						return aVal.localeCompare(bVal, undefined, { numeric: true });
					} else if (sortBy == "modified" || sortBy == "created") {
						return aVal.compareTo(bVal);
					} else {
						if (aVal < bVal) {
							return -1;
						} else if (aVal == bVal) {
							return 0;
						} else {
							return 1;
						}
					}
				}
			});
		},

        isInstallable: function() {
           try {
               if (this.selectedFiles.length != 1)
                   return false;
               if (!this.isLoggedIn && this.path.length > 0)
                   return false;
               return !this.selectedFiles[0].isDirectory()
                    && this.selectedFiles[0].getFileProperties().name == "peergos-app.json";
           } catch (err) {
               return false;
           }
        },
        availableApps: function() {
            if (this.currentDir == null || this.archive != null)
                return [];
            if (this.selectedFiles.length != 1)
                return [];
            return this.availableAppsForFile(this.selectedFiles[0]);
        },
		isSearchable() {
			try {
				if (this.currentDir == null || this.archive != null)
					return false;
				if (this.selectedFiles.length != 1)
					return false;
				if (!this.selectedFiles[0].isDirectory())
					return false;
				var owner = this.currentDir.getOwnerName();
				var me = this.context.username
				if (owner != me) {
					return false;
				}
				return true;
			} catch (err) {
				return false;
			}
		},
		canCreateThumbnail() {
            if (this.selectedFiles.length != 1)
                return false;
            let file = this.selectedFiles[0];
            if (file.props.thumbnail.ref != null) {
                return false;
            }
            var mimeType = file.props.mimeType;
            if (mimeType.startsWith("video")) {
                return this.isStreamingAvailable;
            } else if(mimeType.startsWith("image") || mimeType.startsWith("audio/mpeg")) {
                return true;
            } else {
                return false;
            }
		},
        // what is deleted here can go to our trash first
        canTrashHere() {
            return this.isWritable && this.archive == null && this.canTrash(this.currentDir);
        },
        // an archive that can be written to gets the actions that only rewrite its tail
        canEditArchive() {
            return this.archive != null && this.canWriteToArchive();
        },
        canViewArchiveEntry() {
            try {
                if (this.archive == null || this.selectedFiles.length != 1)
                    return false;
                return this.archiveViewer(this.selectedFiles[0]) != null;
            } catch (err) {
                return false;
            }
        },
        // whether the browser can stream is a property of the browser, so ask it rather than
        // caching an answer from whenever the drive last initialised
        isStreamingAvailable() {
            return this.supportsStreaming();
        },
        canOpen() {
            try {
                if (this.currentDir == null)
                    return false;
                if (this.selectedFiles.length != 1)
                    return false;
                return !this.selectedFiles[0].isDirectory()
            } catch (err) {
                return false;
            }
        },
        hexViewerAlternativeAvailable() {
            if (this.selectedFiles.length == 0)
                return;
            let file = this.selectedFiles[0];
            let filename = file.getName();
            let app = this.getApp(file, this.getPath, false);
            return this.availableApps.length > 0 && app === "hex";
        },
        isMarkup() {
            try {
                if (this.currentDir == null || this.archive != null)
                    return false;
                if (this.selectedFiles.length != 1)
                    return false;
                if (this.selectedFiles[0].isDirectory())
                    return false;
                let file =  this.selectedFiles[0];
                let mimeType = file.getFileProperties().mimeType;
                return mimeType.startsWith("text/x-markdown") ||
                    (mimeType.startsWith("text/") &&
                    (file.getName().endsWith('.md') || file.getName().endsWith('.note')) );
            } catch (err) {
                return false;
            }
        },
        isHTMLViewable() {
            return this.isStreamingAvailable;
        },
        isHTML() {
            try {
                if (this.currentDir == null || this.archive != null)
                    return false;
                if (this.selectedFiles.length != 1)
                    return false;
                if (this.selectedFiles[0].isDirectory())
                    return false;
                let file =  this.selectedFiles[0];
                let mimeType = file.getFileProperties().mimeType;
                return mimeType.startsWith("text/html") ||
                    (mimeType.startsWith("text/") && file.getName().endsWith('.html'));
            } catch (err) {
                return false;
            }
        },
		allowDownloadFolder() {
			try {
				if (this.currentDir == null)
					return false;
				if (this.selectedFiles.length != 1)
					return false;
				if (this.archive != null)
					return this.selectedFiles[0].isDirectory();
                        if (this.path.length == 0 && this.selectedFiles[0].getName() != this.context.username) {
                            return false;
                        }
				return this.selectedFiles[0].isDirectory();
			} catch (err) {
				return false;
			}
		},
        allowViewFolderProperties() {
			try {
                if (!(this.path.length > 0) || this.archive != null) {
                    return false;
                }
				if (this.currentDir == null)
					return false;
				if (this.selectedFiles.length != 1)
					return false;
				return this.selectedFiles[0].isDirectory();
			} catch (err) {
				return false;
			}
        },
        allowViewFileDetails() {
            try {
                if (this.selectedFiles.length != 1 || this.archive != null)
                    return false;
                return !this.selectedFiles[0].isDirectory();
            } catch (err) {
                return false;
            }
        },
        allowCopy() {
            if (this.archive != null)
                return this.isLoggedIn && this.selectedFiles.length == 1;
            return this.isLoggedIn && this.path.length > 0;
        },
		allowShare() {
			// there is no capability to an entry inside an archive: copy it out first
			return this.isLoggedIn && this.path.length > 0 && this.archive == null;
		},
		allowSecretLinkMultiSelect() {
			return this.allowShare && !this.isSecretLink && !this.isNotMe;
		},
		allowMakeAvailableOffline() {
			return this.isLoggedIn && this.archive == null && this.selectedFiles.length == 1
				&& loopback.isLoopbackHost(window.location.hostname);
		},
		allowAddingToLauncher() {
            try {
                if (this.currentDir == null || this.archive != null)
                    return false;
                if (this.selectedFiles.length != 1)
                    return false;
                if (!this.isLoggedIn && this.path.length > 0)
                    return false;
                let file = this.selectedFiles[0];
                let postFix = file.isDirectory() ? '/' : '';
                let link = this.path.join('/') + '/' + file.getName() + postFix;
                let entry = this.shortcuts.shortcutsMap.get(link);
                return entry == null;
            } catch (err) {
                return false;
            }
        },
		isIcsFile() {
			try {
				if (this.currentDir == null)
					return false;
				if (this.selectedFiles.length != 1)
					return false;
				return !this.selectedFiles[0].isDirectory() &&
					this.selectedFiles[0].getFileProperties().name.toUpperCase().endsWith(".ICS");
			} catch (err) {
				return false;
			}
		},
		// the folder being opened while the server is out of reach
		openingOffline() {
			return this.opening && this.$store.state.offline ? this.getPath : null;
		},
		isWritable() {
			try {
				if (this.currentDir == null || this.archive != null)
					return false;
				return this.currentDir.isWritable();
			} catch (err) {
				return false;
			}
		},

		isNotMe() {
			// the context goes before this view does at sign-out, and it is rendered once more
			if (this.currentDir == null || this.context == null)
				return true;

			var owner = this.currentDir.getOwnerName();
			var me = this.context.username
			if (owner === me) {
				return false;
			}
			return true;
		},
		isPasteOptionAvailable() {
		    if (this.archive != null)
		        return this.isPasteToArchiveAvailable(this.pickedFiles);
		    return this.isPasteToFolderAvailable(this.pickedFiles) || this.isPasteToFolderMultiSelectAvailable(this.currentDir);
		},
		isPasteAvailable() {
			return this.archive != null ? this.isPasteToArchiveAvailable(this.selectedFiles) : this.isPasteToFolderAvailable(this.selectedFiles);
		},
	},



	created() {
	    let that = this;
		let illegalFilenames = [
                                    'constructor',
                                    '__defineGetter__',
                                    '__defineSetter__',
                                    'hasOwnProperty',
                                    '__lookupGetter__',
                                    '__lookupSetter__',
                                    'isPrototypeOf',
                                    'propertyIsEnumerable',
                                    'toString',
                                    'valueOf',
                                    '__proto__',
                                    'toLocaleString'
                                  ];
		illegalFilenames.forEach(item => that.disallowedFilenames.set(item, ""));
		window.addEventListener('resize', this.onResize, {passive: true} );
        // Straight to init: listing a folder needs no launcher app, and only adding a
        // shortcut does - which asks for it then. Starting up behind it raced the same
        // init at sign in, and on a new account the loser of that race came back with a
        // CAS conflict that nothing caught, leaving the view behind its spinner for good.
        this.init();
	},

	beforeUnmount() {
		window.removeEventListener('resize', this.onResize );
		clearInterval(this.notHereTimer);
		// a question left open, by going to another view, still has to be answered
		this.confirmHidden();
		// an open still waiting for the apps would otherwise bring the drive back
		this.closed = true;
		// its Undo would put things back out of sight of the view that follows
		if (this.undoToast != null)
			this.$toast.dismiss(this.undoToast);
	},


	watch: {
		// an empty selection is not a selection, whichever way it emptied: on the length, as
		// a watch on the array itself misses a splice
		"selectedFiles.length"(count) {
			if (count == 0) {
				this.picking = false;
				// a menu whose file has gone would paste into the folder on screen
				this.closeMenu();
			}
		},

		// One saved on this device opens, however long that takes. For one that isn't, a read fails, and is tried again
		// and again, which takes minutes when a gateway answers for the server, or nothing does. So 10 s in, a block
		// read that has failed since then (gwt.js notes when, in window.lastFailedRead) means that it isn't here.
		openingOffline(path) {
			clearInterval(this.notHereTimer);
			if (path == null)
				return;
			const since = Date.now();
			this.notHereTimer = setInterval(() => {
				if (Date.now() - since > 10000 && window.lastFailedRead > since)
					this.folderNotOpened(path);
			}, 1000);
		},

		// the server is back: what changed elsewhere meanwhile shows, unless files are picked or open
		"$store.state.offline"(isOffline) {
			if (isOffline || this.selectedFiles.length > 0)
				return;
			this.updateCurrentDir();
			this.purgeTrashInBackground();
		},

		// manually encode currentDir dependencies to get around infinite dependency chain issues with async-computed methods
		context(newContext, oldContext) {
			this.updateCurrentDir();
			if (newContext != null && newContext.username != null) {
				this.updateUsage();
				this.updateQuota();
				const that = this;
			}
		},

		path(newPath, oldPath) {
            // Back comes here without changePath: what is open, asked or ticked is for the folder just left, whose
            // rows stay until the new one answers, and what is done to one by then is done under the new path
            this.opening = true;
            this.selectedFiles = [];
            this.closePasteMenu();
            this.closePrompt();
            this.closeNewImageFilePrompt();
            this.closeNewAppPrompt();
            this.sharedWithState = null;
            this.updateCurrentDir();
		},
		forceSharedRefreshWithUpdate(newCounter, oldCounter) {
			this.updateCurrentDir();
		},
		forceUpdate(newUpdateCounter, oldUpdateCounter) {
			this.updateCurrentDir();
		},

		externalChange(newExternalChange, oldExternalChange) {
			let that = this;
			this.updateSocial(() => {
			    that.updateCurrentDir();
			});
		},

		files(newFiles, oldFiles) {

			// console.log('drive oldFiles: ', oldFiles )
			// console.log('drive newFiles: ', newFiles )

			if (newFiles == null)
				return;

			if (oldFiles == null && newFiles != null)
				return this.processPending();

			if (oldFiles.length != newFiles.length) {
				this.processPending();
			} else {
				for (var i = 0; i < oldFiles.length; i++)
					if (newFiles[i].isWrapper || !oldFiles[i].samePointer(newFiles[i]))
						return this.processPending();
			}
		}
	},



	methods: {
		...Vuex.mapActions([
			'updateQuota',
			'updateUsage',
            'updateSocial',
            'updateMirrorBatId'
		]),

		init() {
		    let that = this;
            streamSaver.createWriteStream("init-sw", null,
                function (url) {
                    console.log('init-sw complete');
                },
                function (seekHi, seekLo, seekLength, uuid) {},
                undefined,
                0
            );
            Vue.nextTick(() => {
                that.setup();
            });
        },
		setup() {
			const that = this;
			if (this.context != null && this.context.username == null) {
			    // open drive from a secret link
			    this.context.getEntryPath().thenApply(function (linkPath) {
				var path = that.initPath == null ? null : decodeURIComponent(that.initPath);
				if (path != null && (path.startsWith(linkPath) || linkPath.startsWith(path))) {
                    that.$store.commit('SET_PATH', path.split('/').filter(n => n.length > 0))
                    if (that.download || that.open) {
                        that.context.getByPath(path)
                            .thenApply(function (file) {
                            if (file == null || ! file.isPresent()) {
                                that.$toast.error(that.translate("DRIVE.MISSING.FOLDER"));
                                return null;
                            }
                            if (! file.get().isDirectory()) {
                                if (that.download) {
                                that.downloadFile(file.get());
                                } else if (that.open) {
                                var open = () => {
                                    const filename = file.get().getName();
                                    that.selectedFiles = that.files.filter(f => f.getName() == filename);
                                    var app = that.getApp(file.get(), path, false);
                                    that.openInApp({filename:filename}, app);
                                    that.openFileOrDir(app, that.getPath, {filename:filename}, false);
                                };
                                that.onUpdateCompletion.push(open);
                                }
                            } else {
                                let app = that.getApp(file.get(), linkPath);
                                that.openFileOrDir(app, linkPath, {path:path});
                            }
                            return null;
                        }).exceptionally(function (throwable) {
                            that.$toast.error(that.cleanError(that.errText(throwable)));
                            return null;
                        });
                    } else if(path.startsWith("/peergos/recommended-apps")) {
                        let appPath = "/peergos/recommended-apps/";
                        that.context.getByPath(appPath + "index.html").thenApply(file => {
                            if (file.ref != null) {
                                var openRecApps = () => {
                                    const filename = "index.html";
                                    that.selectedFiles = that.files.filter(f => f.getName() == filename);
                                    that.sandboxAppName = '$$app-gallery$$';
                                    that.currentFile = file.ref;
                                    that.currentPath = appPath;
                                    that.showAppSandbox = true;
                                };
                                that.onUpdateCompletion.push(openRecApps);
                            }
                            return null;
                        }).exceptionally(function (throwable) {
                            that.$toast.error(that.cleanError(that.errText(throwable)));
                            return null;
                        });
                    }
				} else {
                                    that.$store.commit('SET_PATH', linkPath.split('/').filter(n => n.length > 0))
                                    if (that.download) {
                                        var download = () => {
                                            that.downloadFile(that.files[0]);
				 	};
				 	that.onUpdateCompletion.push(download);
                                    }
                                    if (that.open) {
                                        const props = that.getPropsFromUrl();
                                        var open = () => {
                                            const oneFile = that.files.length == 1;
                                            const openSubdir = props.args != null && props.args.path != null;
                                            const appDir = "Drive" != that.getApp(that.currentDir, linkPath);
                                            if (props.args != null && props.args.filename != null && props.args.filename != "") {
                                                // if props name a file, open it
                                                that.appArgs = props.args;
                                                const filename = props.args.filename;
                                                that.selectedFiles = that.files.filter(f => f.getName() == filename);
					        var app = props.app || that.getApp(that.selectedFiles[0], that.getPath, false);
                                                that.openInApp(props.args, app);
                                                that.openFileOrDir(app, that.getPath, props.args, false);
                                            } else if (openSubdir) {
                                                // if props name a dir, open it
                                                that.appArgs = props.args;
					        var app = props.app || that.getApp(that.currentDir, that.getPath, false);
                                                that.openInApp(props.args, app);
                                                that.openFileOrDir(app, that.getPath, props.args, false);
                                            } else if (oneFile && !appDir) { // if there is exactly 1 file, open it
                                                const filename = that.files[0].getName();
                                                that.selectedFiles = that.files;
					                            let inbuiltApps = that.getInbuiltApps(that.files[0]);
					                            if (inbuiltApps.length > 0 && inbuiltApps[0].name != "hex" && inbuiltApps[0].name != "editor") {
                                                    that.openInApp({filename:filename}, inbuiltApps[0].name);
                                                    that.openFileOrDir(inbuiltApps[0].name, that.getPath, {filename:filename}, false);
                                                } else { //get from recommended apps if possible
                                                    let recommendedApp = that.getRecommendedViewer(that.files[0]);
                                                    if (recommendedApp != null) {
                                                        that.readAppProperties(recommendedApp, "/peergos/recommended-apps/").thenApply(props => {
                                                            if (props == null) {
                                                                var app = that.getApp(that.files[0], that.getPath, false);
                                                                that.openInApp({filename:filename}, app);
                                                                that.openFileOrDir(app, that.getPath, {filename:filename}, false);
                                                            } else {
                                                                that.sandboxAppName = recommendedApp;
                                                                that.currentFile= that.files[0];
                                                                that.currentPath= that.getPath
                                                                that.appSandboxProps = props;
                                                                that.showAppSandbox = true;
                                                            }
                                                        });
                                                    } else {
                                                        var app = that.getApp(that.files[0], that.getPath, false);
                                                        that.openInApp({filename:filename}, app);
                                                        that.openFileOrDir(app, that.getPath, {filename:filename}, false);
                                                    }
                                                }
                                            } else {
                                                // open a directory
                                                let app = that.getApp(that.currentDir, linkPath);
                                                that.openFileOrDir(app, linkPath, {filename:""});
                                            }
				 	};
                                        // first init history with drive so back button/close app works
                                        that.openFileOrDir("Drive", that.getPath, {filename:""}, false);
				 	that.onUpdateCompletion.push(open);
                                    }
				}
			    });
			} else {
				loginReads.whenFinished(() => this.purgeTrashInBackground());
				const props = this.getPropsFromUrl();

				// const app = props == null ? null : props.app;
				// const path = props == null ? null : props.path;
				// const filename = props == null ? null : props.filename;

				const pathFromUrl = props == null ? null : props.path;
				const appFromUrl = props == null ? null : props.app;
				const argsFromUrl = props == null ? null : props.args;

				const apps = ['Calendar', 'AddressBook', 'NewsFeed', 'Social', 'Launcher', 'SharedWith']

				if (pathFromUrl != null && !apps.includes(appFromUrl) ) {

					this.showSpinner = true;

					let open = () => {
					    that.openInApp(argsFromUrl, appFromUrl)
					};
					this.onUpdateCompletion.push(open);

					this.$store.commit('SET_PATH', pathFromUrl.split('/').filter(n => n.length > 0))

				} else {
					this.$store.commit('SET_PATH', [this.context.username])
					this.updateHistory('Drive', this.getPath, {filename:""})
				}
                                that.updateUsage()
                                that.updateQuota()
                                that.updateMirrorBatId()
                    
				this.updateSocial(() => {
                    

                    that.context.getPaymentProperties(false).thenApply(function (paymentProps) {
                        if (paymentProps.isPaid())
                            that.paymentProperties = paymentProps;
                    });
                });
			}
			this.showPendingServerMessages();
		},

        selectAllOrNone() {
            if (this.selectedFiles.length == this.files.length) {
                this.selectedFiles = [];
            } else {
                this.selectedFiles = this.files.slice();
            }
        },

        appInstallSuccess(appName) {
        },

		// A column heading is both: it picks the property, and picking the one already in
		// force turns the order around. The menu separates them - an entry per property and
		// one that only turns the order around - so neither has to guess what a click meant.
		setSortBy(prop) {
			if (this.sortBy == prop)
				this.toggleSortOrder();
			else
				this.setSortProperty(prop);
		},

		setSortProperty(prop) {
			this.sortBy = prop;
			localStorage.setItem("sortBy", prop);
		},

		toggleSortOrder() {
			this.normalSortOrder = ! this.normalSortOrder;
			localStorage.setItem("normalSortOrder", this.normalSortOrder);
		},

		onResize() {
			this.closeMenu()
		},
        installApp() {
            this.closeMenu();
            this.showAppInstallation = true;
        },
        closeAppInstallation() {
            this.showAppInstallation = false;
            this.forceSharedRefreshWithUpdate++;
        },
        runApp() {
            this.closeMenu();
            this.showAppRunner = true;
        },
        closeAppRunner() {
            this.showAppRunner = false;
            this.forceSharedRefreshWithUpdate++;
        },
        offlineRoot(file) {
            return {
                writer: peergos.shared.user.fs.OfflineCaps.rootWriter(file),
                mapKey: peergos.shared.user.fs.OfflineCaps.rootMapKey(file)
            };
        },
        checkOfflinePinned() {
            this.offlinePinned = null;
            if (! this.allowMakeAvailableOffline)
                return;
            let file = this.selectedFiles[0];
            let that = this;
            if (file.isWrapper) {
                // a row still filling in has no pointer yet to ask by
                file.getFile().thenApply(f => {
                    if (that.selectedFiles.length == 1 && that.selectedFiles[0] === file)
                        that.checkOfflinePinned();
                }).exceptionally(t => console.log("Couldn't check offline state: " + that.errText(t)));
                return;
            }
            this.localPost("/peergos/v0/offline/is-pinned", JSON.stringify({root: this.offlineRoot(file)}))
                .then(res => {
                    if (that.selectedFiles.length == 1 && that.selectedFiles[0] === file)
                        that.offlinePinned = res.pinned;
                }).catch(e => console.log("Couldn't check offline state: " + that.errText(e)));
        },
        makeAvailableOffline() {
            this.closeMenu();
            if (this.selectedFiles.length != 1)
                return;
            let file = this.selectedFiles[0];
            let name = file.getName();
            let that = this;
            peergos.shared.user.fs.OfflineCaps.collect(file, "/" + this.path.join("/"), this.context).thenApply(groups => {
                let body = {
                    root: that.offlineRoot(file),
                    groups: groups.toArray([]).map(g => ({owner: g.owner, writer: g.writer, caps: Array.from(g.caps)}))
                };
                that.localPost("/peergos/v0/offline/add", JSON.stringify(body)).then(() => {
                    that.$toast.info(that.translate("DRIVE.KEEP.OFFLINE.DONE").replace("$NAME", name));
                }).catch(e => that.showToastError(that.cleanError(that.errText(e))));
            }).exceptionally(t => {
                that.showToastError(that.cleanError(that.errText(t)));
            });
        },
        removeOfflineAccess() {
            this.closeMenu();
            if (this.selectedFiles.length != 1)
                return;
            let file = this.selectedFiles[0];
            let name = file.getName();
            let that = this;
            this.localPost("/peergos/v0/offline/remove", JSON.stringify({root: this.offlineRoot(file)})).then(() => {
                that.$toast.info(that.translate("DRIVE.KEEP.OFFLINE.REMOVED").replace("$NAME", name));
            }).catch(e => that.showToastError(that.cleanError(that.errText(e))));
        },
        createThumbnail() {
            this.closeMenu();
            if (this.selectedFiles.length != 1)
                return false;
            let file = this.selectedFiles[0];
            let that = this;
            file.calculateAndUpdateThumbnail(this.context.network, this.context.crypto).thenApply(res => {
                if (res) {
                    that.currentDirChanged();
                }
             });
        },
		showPendingServerMessages() {
			// let context = this.getContext();
			let that = this;
			this.context.getServerConversations().thenApply(function (conversations) {
				let allConversations = [];
				let conv = conversations.toArray();
				conv.forEach(function (conversation) {
					let arr = conversation.messages.toArray();
					let lastMessage = arr[arr.length - 1];
					allConversations.push({
						id: lastMessage.id(), sendTime: lastMessage.getSendTime().toString().replace("T", " "),
						contents: lastMessage.getContents(), previousMessageId: lastMessage.getPreviousMessageId(),
						from: lastMessage.getAuthor(), msg: lastMessage
					});
					arr.forEach(function (message) {
						that.messageMonitors.push({
							id: message.id(), sendTime: message.getSendTime().toString().replace("T", " "),
							contents: message.getContents(), previousMessageId: message.getPreviousMessageId(),
							from: message.getAuthor(), msg: message
						});
					});
				});
				if (allConversations.length > 0) {
					Vue.nextTick(function () {
						allConversations.forEach(function (msg) {
							that.conversationMonitors.push(msg);
						});
					});
				}
			}).exceptionally(function (throwable) {
                console.log(throwable.getMessage());
			});
		},
		showFiles(data) {
			// this.path = data.path;
			this.$store.commit('SET_PATH', data.path)

		},
		processPending() {
			for (var i = 0; i < this.onUpdateCompletion.length; i++) {
				this.onUpdateCompletion[i].call();
			}
			this.onUpdateCompletion = [];
		},

                back() {
                    this.previouslyOpenedApp = {path: '', filename: '', app: ''};
                    history.back();
                },

                showDrive() {
                    this.previouslyOpenedApp = {path: '', filename: '', app: ''};
                    this.updateHistory("Drive", this.getPath, {filename:""});
                },

		// Back from the editor with unsaved changes: stay on it, and let it ask
		closeAppsFromUrl() {
		    const editor = this.$refs.codeEditor;
		    if (this.showCodeEditor && editor != null && editor.dirty) {
		        history.forward();
		        editor.close();
		        return;
		    }
		    this.closeApps();
		},

		closeApps() {
		    this.previouslyOpenedApp = {path: '', filename: '', app: ''};
		    this.showGallery = false;
		    this.detailsFile = null;
		    this.showShare = false;
            this.showIdentityProof = false;
		    this.showPdfViewer = false;
		    this.showCodeEditor = false;
		    this.showMarkupViewer = false;
		    this.showAppSandbox = false;
		    this.showTextViewer = false;
		    this.showHexViewer = false;
		    this.showSearch = false;
		    this.viewerFile = null;
		},

		navigateToAction(directory) {
			let newPath = directory.startsWith("/") ? directory.substring(1).split('/') : directory.split('/');
			let currPath = this.path;
			if (newPath.length != currPath.length) {
				this.changePath(directory);
			} else {
				for (var i = 0; i < newPath.length; i++) {
					if (newPath[i] != currPath[i]) {
						this.changePath(directory);
						return;
					}
				}
			}
		},
        appOpen(appName) {
            this.closeMenu();
            this.sandboxAppName = appName;
            this.currentFile= this.selectedFiles[0];
            this.currentPath= this.getPath;
            this.showAppSandbox = true;
        },
        closeAppSandbox(reloadDrive) {
            this.showAppSandbox = false;
            this.appSandboxProps = null;
            if (reloadDrive) {
                this.showDrive();
            }
            if(this.htmlAnchor.length > 0) {
                let file = this.selectedFiles[0];
                let filename = file.getName();
                let writable = file.isWritable();
                let userApps = this.availableAppsForFile(file);
                var args = {filename:filename}
                this.appArgs = args;
                if (userApps.length == 1) {
                    this.openFileOrDir(userApps[0].name, this.getPath, args, writable);
                } else {
                    var app = this.getApp(file, this.getPath, writable);
                    this.openFileOrDir(app, this.getPath, args, writable);
                }
            }
            this.htmlAnchor = "";
        },
	    openInApp(args, app) {
                if (app == null || app == "" || app == "Drive") {
                    this.closeApps();
                    return;
                }
                if (this.previouslyOpenedApp.path == this.getPath && this.previouslyOpenedApp.filename == args.filename && this.previouslyOpenedApp.app == app) {
                    return;
                }
                this.appArgs = args;
		        this.selectedFiles = this.files.filter(f => f.getName() == args.filename);
                let that = this;
                // A listing row is a lazy wrapper until it is asked for the real file, and a
                // wrapper reports a size of zero. Handing one to a viewer gives it an empty
                // file: the pdf viewer opens on nothing at all and says the document is empty.
                let chosen = this.selectedFiles[0];
                if (chosen != null && chosen.isWrapper)
                    return chosen.getFile().thenApply(f => that.openInApp(args, app))
                        .exceptionally(t => that.standInFailed(chosen.getName(), t));
                this.closeApps();
                this.viewerFile = this.selectedFiles[0] || null;
                if (app == "Gallery")
                    that.showGallery = true;
                else if (app == "pdf")
                    that.showPdfViewer = true;
                else if (app == "editor")
                    that.showCodeEditor = true;
                else if (app == "identity-proof")
                    that.showIdentityProof = true;
                else if (app == "hex")
                    that.showHexViewer = true;
                else if (app == "markdown" || app == "markup")
                    that.showMarkupViewer = true;
                else if (app == "htmlviewer") {
                    that.sandboxAppName = "htmlviewer";
                    that.currentFile= that.selectedFiles[0];
                    that.currentPath= that.getPath;
                    that.showAppSandbox = true;
                } else if (app == "search") {
                    that.showSearch = true;
                } else {
                    that.appOpen(app);
                }
                this.previouslyOpenedApp = {path: this.getPath, filename: args.filename, app: app};
		},
		openSearch(fromRoot) {
			var path = fromRoot ? "/" + this.context.username : this.getPath;

			if (!fromRoot) {
				// if (this.isNotBackground) {
				// 	path = path + this.selectedFiles[0].getFileProperties().name;
				// } else {
					path = path.substring(0, path.length - 1);
				// }
			}
			this.searchPath = path;
			this.showSearch = true;
			this.updateHistory("search", this.getPath, {filename:""});

			this.closeMenu();
		},
		closeSearch() {
			this.showSearch = false;
		},
		updateCurrentDir() {
			this.updateCurrentDirectory(null, null);
		},
		/** The free space in someone else's folder that we can write to, if they have limited it */
		updateSharedFolderSpace() {
			let dir = this.currentDir;
			this.sharedFolderFree = null;
			if (dir == null || ! dir.isWritable() || dir.getOwnerName() == this.context.username)
				return;
			let that = this;
			this.context.getWriteUsageInfo(dir).thenApply(info => {
				if (that.currentDir === dir && info.hasAvailable())
					that.sharedFolderFree = info.getAvailableBytes();
			}).exceptionally(t => { console.log(t); return null; });
		},
		updateCurrentDirectory(selectedFilename, callback) {
		    if (this.context == null)
			return Promise.resolve(null);
		    var path = this.getPath;
		    var that = this;
		    var trimmed = path.endsWith("/") ? path.substring(0, path.length - 1) : path;
		    // moving around inside the archive we are already reading
		    if (this.archive != null && trimmed.startsWith(this.archive.path + "/")) {
		        this.openArchiveAt(this.archive.file, this.archive.path,
		                           trimmed.substring(this.archive.path.length + 1), selectedFilename, callback);
		        return Promise.resolve(null);
		    }
		    this.context.getByPath(path).thenApply(function (fileOpt) {
		        if (fileOpt.isPresent()) {
                    let file = fileOpt.get();
                    file.getLatest(that.context.network).thenApply(updated => {
                        if (that.movedOnFrom(path, callback))
                            return;
                        if (! updated.isDirectory()) {
                            if (that.isArchiveFile(updated.getFileProperties())) {
                                that.openArchiveAt(updated, trimmed, "", selectedFilename, callback);
                                return;
                            }
                            // go to parent if we tried to navigate to file
                            if (path.endsWith("/"))
                                path = path.substring(0, path.length-1)
                            let index = path.lastIndexOf("/");
                            that.changePath(path.substring(0, index));
                            that.updateCurrentDirectory(selectedFilename, callback);
                            return;
                        }
                        that.leaveArchive();
                        that.currentDir = updated;
                        that.updateSharedFolderSpace();
                        that.updateFiles(selectedFilename, callback, path);
                    }).exceptionally(function (throwable) {
                        that.folderNotOpened(path, throwable, selectedFilename, callback);
                    });
                } else {
                    // the path may descend into a zip archive rather than not exist
                    that.findArchive(trimmed, "", function(archiveFile, archivePath, entryPath) {
                        if (that.movedOnFrom(path, callback))
                            return;
                        that.openArchiveAt(archiveFile, archivePath, entryPath, selectedFilename, callback);
                    }, function() {
                        if (that.movedOnFrom(path, callback))
                            return;
                        that.showSpinner = false;
                        that.$toast.error(that.translate("DRIVE.MISSING.FOLDER"));
                        if (!that.isSecretLink && path.startsWith("/" + that.context.username)) {
                            if (path.endsWith("/"))
                                path = path.substring(0, path.length-1)
                            let index = path.lastIndexOf("/");
                            that.changePath(path.substring(0, index));
                            that.updateCurrentDirectory(selectedFilename, callback);
                        } else
                            that.stayUnopened(callback);
                    });
                }
		    }).exceptionally(function (throwable) {
			    that.folderNotOpened(path, throwable, selectedFilename, callback);
		    });
		},

		/** True when the drive has opened another folder since this one was asked for, or since something
		 *  was started in it. Its answer is then dropped: shown, it would list its files under the other
		 *  folder's trail, and the next action would go to a folder the trail doesn't name. The folder the
		 *  drive is in now is read on its own. Whatever waited on the callback still goes on. */
		movedOnFrom(path, callback) {
		    if (path == this.getPath)
			return false;
		    if (callback != null)
			callback();
		    return true;
		},

		/** The folder, or its listing, could not be read. The spinner that was put up for it
		 *  comes down, the reason is said - offline, that it is not on this device - and the
		 *  view goes back up to the parent, which was readable, since the path already names
		 *  the folder. */
		folderNotOpened(path, throwable, selectedFilename, callback) {
		    if (this.movedOnFrom(path.endsWith("/") ? path : path + "/", callback))
			return;
		    this.showSpinner = false;
		    loginReads.finish(this.context);
		    let message = this.noteOffline(throwable) || this.$store.state.offline ?
			this.translate("DRIVE.OFFLINE.FOLDER") : this.failureText(throwable);
		    this.$toast.error(message, {id: 'folder'});
		    // up a level, unless this was the root itself, which has nowhere to go
		    if (!this.isSecretLink && this.context != null && path.startsWith("/" + this.context.username + "/")) {
			if (path.endsWith("/"))
			    path = path.substring(0, path.length-1)
			let index = path.lastIndexOf("/");
			this.changePath(path.substring(0, index));
			this.updateCurrentDirectory(selectedFilename, callback);
		    } else
			this.stayUnopened(callback);
		},

		/** The drive stays at a folder it couldn't open. Nothing of the one before it does: what is done to
		 *  a file goes by the path. A refresh that failed leaves its files. What waits on the callback goes on. */
		stayUnopened(callback) {
		    if (this.opening) {
			this.opening = false;
			this.onUpdateCompletion = []; // a viewer, say, for a file that isn't here
			this.leaveArchive();
			this.currentDir = null;
			this.updateSharedFolderSpace();
			this.files = [];
		    }
		    if (callback != null)
			callback();
		},

		/** What a failed write or download says: that we are offline, when that is why, or
		 *  else the server's message, decoded. */
		failureText(throwable) {
		    if (this.noteOffline(throwable))
			return this.translate("DRIVE.OFFLINE");
		    let message = throwable.getMessage();
		    if (message != null) {
			try {
			    return this.uriDecode(message);
			} catch (e) {
			    return message; // not url encoded after all, as a bare % shows
			}
		    }
		    // a lookup that found nothing has no message, and decoding none threw, inside the
		    // very handler that was to say what went wrong
		    return String(throwable).indexOf("NoSuchElementException") >= 0 ?
			this.translate("DRIVE.NOT.FOUND") : String(throwable);
		},

                buildCapWrapper(cap, listedPath) {
                const that = this;
                    const name = cap.name();
                    const filePath = listedPath + "/" + name;
                    const isDir = cap.isDir();
                    const mimeType = cap.mimeType();
                    const created = cap.created();
                    const writable = cap.isWritable();
                    const type = peergos.shared.user.fs.FileProperties.getType(mimeType, isDir);
                    
                    return {
                        isWrapper: true,
                        cap: cap,
                        directChildrenCount: "Loading..",
                        getFileProperties: function() {
                            return this.props;
                        },
                        isDirectory: function() {
                            return isDir;
                        },
                        getBase64Thumbnail: function() {
                            return "";
                        },
                        getName: function() {
                            return name;
                        },
                        props: {
                            name: name,
                            modified: created,
                            created: created,
                            thumbnail: {ref:null},
                            mimeType: mimeType,
                            getType: function() {
                                return type;
                            },
                            sizeLow() {
                                return 0;
                            },
                            sizeHigh() {
                                return 0;
                            }
                        },
                        getInputStream: function(net, crypto, sizeHigh, sizeLow, progress) {
                            return that.context.getByPath(filePath).thenCompose(function(file){return file.get().getInputStream(net, crypto, file.get().getFileProperties().sizeHigh(), file.get().getFileProperties().sizeLow(), progress);});
                        },
                        getBufferedInputStream: function(net, crypto, sizeHigh, sizeLow, nChunks, progress) {
                            return that.context.getByPath(filePath).thenCompose(function(file){return file.get().getBufferedInputStream(net, crypto, file.get().getFileProperties().sizeHigh(), file.get().getFileProperties().sizeLow(), nChunks, progress);});
                        },
                        getFile: function() {
                            const wrapper = this;
                            return that.context.getByPath(filePath).thenApply(function(file){
                                for (field in file.get()) {
                                    wrapper[field] = file.get()[field];
                                }
                                wrapper.thumbnail = null;
                                wrapper.isWrapper = false;
                                if (file.get().isDirectory())
                                    file.get().getDirectChildrenCount(that.context.network).thenApply(count => {
                                        wrapper.directChildrenCount = count;
                                    });
                                return file.get();
                            });
                        },
                        rename: function(newName, parent, ourPath, context) {
                            return that.context.getByPath(filePath).thenCompose(function(file){return file.get().rename(newName, parent, ourPath, context);});
                        },
                        isWritable: function() {
                            return writable;
                        },
                        samePointer: function(file) {
                            return cap.equals(file.cap);
                        },
                        name: name,
                    }
                },

                /** A row still filling in is a stand-in, as made above, and acting on it needs its
                 *  file, which it looks up by the path it was listed at. When that fails - offline,
                 *  or the file was moved or deleted since the folder was listed - this says which and
                 *  why; before, nothing was said and nothing happened. It also answers what fails in
                 *  the step after, which nothing answered either. One toast a name, which goes by
                 *  itself, so that a few rows gone can't stack up over a download's progress. */
                standInFailed(name, throwable) {
                    this.$toast.error(name + ": " + this.failureText(throwable), {id: "row-failed:" + name});
                    return null;
                },

                setChildCount(byName, name, file) {
                    file.getDirectChildrenCount(this.context.network).thenApply(count => {
                        const wrapper = byName[name];
                        if (count.value_0 >= 500)
                            wrapper.directChildrenCount = "> 500";
                        else
                            wrapper.directChildrenCount = count.value_0;    
                    });
                },

		updateFiles(selectedFilename, callback, listedPath) {
			var current = this.currentDir;
			if (current == null)
				return Promise.resolve([]);
			let that = this;
			// the folder being listed, where its stand-ins look their files up: the path that was read, when
			// the caller has it, as the drive may have moved on since
			if (listedPath == null)
				listedPath = this.getPath;
			// let context = this.getContext();
			let path = that.path.length == 0 ? ["/"] : that.path;
			let directoryPath = peergos.client.PathUtils.directoryToPath(path);
			// app folders are hidden system folders, but the launcher's Browse App Data comes here to show them
			let showHidden = that.path.length >= 2 && that.path[1] == ".apps";
                        if (current.capTrie.isPresent())
                            return that.context.getDirectorySharingState(directoryPath).thenApply(function (updatedSharedWithState) {
                                return current.getChildren(that.context.crypto.hasher, that.context.network).thenApply(function (children) {
					if (that.movedOnFrom(listedPath, callback))
					    return;
					that.sharedWithState = updatedSharedWithState;
					var arr = children.toArray();
					that.showSpinner = false;
					that.opening = false;
					let notHiddenFiles = arr.filter(function (f) {
                                            return showHidden || !f.getFileProperties().isHidden;
                                        });
                                        let allowedFiles = notHiddenFiles.filter(function (f) {
                                            return that.disallowedFilenames.get(f.getName()) == null
                                                && !f.getName().includes("/");
                                        });
                                        if (notHiddenFiles.length != allowedFiles.length) {
                                            console.log('Folder contains files with disallowed filenames!');
                                        }
					that.files = allowedFiles;
                                        loginReads.finish(that.context);
                                        if (selectedFilename != null) {
                                            that.selectedFiles = that.files.filter(f => f.getName() == selectedFilename);
                                            that.openFile();
                                        } else {
                                            that.selectedFiles = [];
                                        }
                                        if (callback != null) {
                                            callback();
                                       }
			    }).exceptionally(function (throwable) {
				that.folderNotOpened(listedPath.slice(0, -1), throwable, selectedFilename, callback);
			    });
                        }).exceptionally(function (throwable) {
			    that.folderNotOpened(listedPath.slice(0, -1), throwable, selectedFilename, callback);
			});
			
                        current.getChildrenCapabilities(that.context.crypto.hasher, that.context.network).thenApply(function(childCaps) {
                            if (that.movedOnFrom(listedPath, callback))
                                return;
                            that.showSpinner = false;
                            that.opening = false;
                            var arr = childCaps.toArray();
                            for (idx in arr) {
                                arr[idx].name = function(){return this.name_0.name_0}
                            }
                            let allowedFiles = arr.filter(function (f) {
                                return that.disallowedFilenames.get(f.name()) == null
                                    && !f.name().includes("/") && (that.path.length != 1 || [".keystore", ".apps", ".capabilitycache", ".from-friends.cborstream", ".groups-from-friends.cborstream", ".from-us.cborstream", ".feed", ".posts", ".annotations", ".blocked-usernames.txt", ".blocked-users.cbor", ".profile", ".messaging", ".social-state.cbor", ".transactions", ".trash", "shared"].indexOf(f.name()) == -1);
                            });
                            if (arr.length != allowedFiles.length && that.path.length != 1) {
                                console.log('Folder contains files with disallowed filenames!');
                            }
                            that.files = allowedFiles.map(cap => that.buildCapWrapper(cap, listedPath));
                            // the reactive copies, so filling them in below re-renders their rows
                            const byName = {};
                            that.files.forEach(w => byName[w.getName()] = w);
                            const remaining = {"count":allowedFiles.length}
                            that.context.getDirectorySharingState(directoryPath).thenApply(function (updatedSharedWithState) {
                                if (that.movedOnFrom(listedPath, callback))
                                    return;
                                that.sharedWithState = updatedSharedWithState;
                                if (allowedFiles.length == 0) {
                                    // no rows to fill in, so what comes after them below is done here
                                    loginReads.finish(that.context);
                                    that.selectedFiles = [];
                                    if (callback != null)
                                        callback();
                                }
                                    
                                current.getChildrenFromCaps(peergos.client.JsUtil.asSet(allowedFiles), {accept:function(results) {
                                    var arr = results.toArray();
                                    // the names above are listed before we know which are hidden
                                    let hiddenWrappers = showHidden ? [] : arr.filter(f => f.getFileProperties().isHidden).map(f => byName[f.getName()]);
                                    if (hiddenWrappers.length > 0)
                                        that.files = that.files.filter(w => hiddenWrappers.indexOf(w) == -1);
                                    for (var idx=0; idx < arr.length; idx++) {
                                        var wrapper = byName[arr[idx].getName()];
                                        var file = arr[idx];
                                        for (field in file) {
                                           wrapper[field] = file[field];
                                        }
                                        wrapper.thumbnail = null; // Remove cached empty thumbnails
                                        wrapper.isWrapper = false;
                                        if (file.isDirectory())
                                            that.setChildCount(byName, arr[idx].getName(), file);
                                    }
                                    remaining.count -= arr.length;
                                    if (remaining.count == 0) {
                                        loginReads.finish(that.context);
                                        if (selectedFilename != null) {
                                            that.selectedFiles = that.files.filter(f => f.getName() == selectedFilename);
                                            that.openFile();
                                        } else {
                                            // A pick made on this listing while its entries were loading stands, or the
                                            // Copy or Cut that follows it does nothing; one from an earlier listing goes.
                                            // A menu that is open stays with its file.
                                            let menuFile = that.menuTarget;
                                            that.selectedFiles = menuFile != null ? that.files.filter(f => f.cap.equals(menuFile.cap)) :
                                                that.selectedFiles.filter(f => that.files.indexOf(f) >= 0);
                                        }
                                        if (callback != null) {
                                            callback();
                                        }
                                    }
                                           
                                }}, that.context.crypto.hasher, that.context.network).exceptionally(t => console.log(t)).thenApply(() => {
                                    // a row that couldn't be read stays as it is, and what waits for the listing goes on
                                    if (remaining.count > 0 && callback != null)
                                        callback();
                                });
                            }).exceptionally(function (throwable) {
				that.folderNotOpened(listedPath.slice(0, -1), throwable, selectedFilename, callback);
			    });
			}).exceptionally(function (throwable) {
				that.folderNotOpened(listedPath.slice(0, -1), throwable, selectedFilename, callback);
			});
		},

		getThumbnailURL(file) {
			// cache thumbnail to avoid recalculating it
			if (file.thumbnail != null)
				return file.thumbnail;
			var thumb = file.getBase64Thumbnail();
			file.thumbnail = thumb;
			return thumb;
		},

		goBackToLevel(level) {
			// By default let's jump to the root.

			// this.changePath('/');
			var newLevel = level || 0,
				path = this.path.slice(0, newLevel).join('/');

			if (newLevel < this.path.length) {
				this.changePath(path);
			} else if (newLevel == this.path.length) {
				this.currentDirChanged();
			}
		},

		askMkdir() {
			if (this.refusedOffline())
				return;
		    let that = this;
			this.prompt_placeholder = this.translate("NEW.FOLDER.NAME.LABEL");
			this.prompt_message = this.translate("NEW.FOLDER.NAME.MESSAGE");
			this.prompt_value = '';
			this.prompt_action = this.translate("PROMPT.OK");
			this.prompt_consumer_func = function (prompt_result) {
				if (prompt_result === null)
					return;
				let folderName = prompt_result.trim();
				if (folderName === '')
					return;
				if (folderName === '.' || folderName === '..')
					return;
				if (folderName.includes("/"))
					return;
                if (that.disallowedFilenames.get(folderName) != null) {
                    that.showToastError(that.translate("DRIVE.FOLDERNAME.INVALID"));
                    return;
                }
				this.mkdir(folderName);
			}.bind(this);
			this.showPrompt = true;
		},

		confirmDelete(file, deleteFn) {
		    const extra = file.isDirectory() ? this.translate("DRIVE.DELETE.FILE2") : "";
		    this.prompt_placeholder = null;
                    this.prompt_message = this.translate("DRIVE.DELETE.FILE") + ` ${file.getName()} ${extra}?`;
		    this.prompt_value = '';
		    this.prompt_consumer_func = deleteFn;
		    this.prompt_action = this.translate("PROMPT.OK");
		    this.showPrompt = true;
		},

		closeWarning() {
			this.showWarning = false;
		},
		confirmDownload(file, downloadFn) {
			var size = this.getFileSize(file.getFileProperties());
			if (this.isStreamingAvailable || size < 50 * 1024 * 1024)
				return downloadFn();
			var sizeMb = (size / 1000 / 1000) | 0;
		    this.warning_message = this.translate("DRIVE.DOWNLOAD.WARN").replace("$NAME", file.getName()).replace("$SIZE", sizeMb);
			if (this.detectFirefoxWritableSteams()) {
				this.warning_body = "Firefox has added support for streaming behind a feature flag. To enable streaming; open about:config, enable 'javascript.options.writable_streams' and then open a new tab";
			} else {
				this.warning_body = "We recommend Chrome for downloads of large files. Your browser doesn't support it and may crash or be very slow";
			}
			this.warning_consumer_func = downloadFn;
			this.showWarning = true;
		},

		switchView() {
			this.isGrid = !this.isGrid;
                        localStorage.setItem("isGrid", this.isGrid);
		},

		currentDirChanged() {
			// force reload of computed properties
			this.forceUpdate++;
		},


		openLinkInNewTab(url) {
			let link = document.createElement('a')
			let click = new MouseEvent('click')

			link.rel = "noopener noreferrer";
			link.target = "_blank"
			link.href = url
			link.dispatchEvent(click)
		},

		getMirrorBatId(file) {
			return file.getOwnerName() == this.context.username ? this.mirrorBatId : java.util.Optional.empty()
		},

		mkdir(name) {
			this.showSpinner = true;
			var that = this, from = this.getPath;
			this.currentDir.mkdir(name, this.context.network, false, this.getMirrorBatId(this.currentDir), this.context.crypto)
				.thenApply(function (updatedDir) {
					that.updateUsage();
					if (that.movedOnFrom(from))
						return;
					that.currentDir = updatedDir;
					that.updateFiles();
					that.showSpinner = false;
				}.bind(this)).exceptionally(function (throwable) {
					that.showSpinner = false;
					that.$toast.error(that.failureText(throwable), {timeout:false, id: 'mkdir'})
					that.updateUsage();
				});
		},
        viewFolderProperties() {
            if (this.selectedFiles.length != 1)
                return;
            this.closeMenu();
            let file = this.selectedFiles[0];
            let path = this.getPath;
            let that = this;
            // Open now and count in the background: on a big tree the count takes minutes, and
            // it was done first, under a spinner nothing could close.
            this.folder_properties = {folderName: file.getName(), fileCount: 0, folderCount: 0, actualSize: 0,
                counted: false, failure: null, closed: false};
            this.showFolderProperties = true;
            let shown = this.folder_properties;
            // a row still filling in is a stand-in, which has no folder to list
            let ready = file.isWrapper ? file.getFile() : peergos.shared.util.Futures.of(file);
            ready.thenCompose(folder => that.calculateTotalSize(folder, path, shown, () => shown.closed))
                .thenApply(totals => {
                    shown.counted = true;
                }).exceptionally(throwable => {
                    shown.failure = that.failureText(throwable);
                    return null;
                });
        },
        viewFileDetails() {
            if (this.selectedFiles.length != 1)
                return;
            this.closeMenu();
            this.detailsFile = this.selectedFiles[0];
        },
	showToastError: function(message) {
            this.$toast.error(message, {timeout:false});
        },
    zipAndDownloadMultiSelect() {
        if (this.currentDir == null)
            return false;
        // on android the download manager does the streaming, so no service worker is needed
        if (this.isStreamingAvailable || this.isLocalhostAndroid()) {
            if (this.archive != null)
                return this.downloadArchiveSelection();
            this.zipAndDownloadFolders();
        } else {
            this.showToastError(this.translate("DRIVE.ZIP.ERROR"));
        }
    },
    reduceTotalSize(index, path, files, accumTotalSize, stats, future) {
        let that = this;
        if (files.length == index) {
            var folderCount = 0;
            for(var i = 0; i < files.length; i++) {
                if (files[i].isDirectory()) {
                    folderCount = folderCount + 1;
                }
            }
            // Down before asking, as zipAndDownloadFolder does: the spinner is drawn over dialogs,
            // so left up it covers the question, which then can never be answered.
            this.showSpinner = false;
            this.confirmZipAndDownloadOfFolders(folderCount, stats,
                () => {
                    that.showConfirm = false;
                    future.complete(true);
                },
                () => {
                    that.showConfirm = false;
                    future.complete(false);
                }
            );
        } else {
            let file = files[index];
            this.calculateTotalSize(file, path).thenApply(statistics => {
                let updatedAccumTotalSize = statistics.actualSize + accumTotalSize;
                stats.push(statistics);
                if (file.isDirectory() && statistics.fileCount == 0) {
                    that.$toast(this.translate("DRIVE.EMPTY.FOLDER").replace("$NAME", file.getName()));
                    future.complete(false);
                } else {
                    that.reduceTotalSize(index + 1, path, files, updatedAccumTotalSize, stats, future);
                }
            }).exceptionally(throwable => {
                that.showSpinner = false;
                that.$toast.error(that.failureText(throwable), {timeout: false});
                future.complete(false);
                return null;
            });
        }
    },
    reduceCollectFilesToZip(index, path, files, accumulatorList, futureCollectFiles) {
        let that = this;
        if (files.length == index) {
            futureCollectFiles.complete(true);
        } else {
            let file = files[index];
            let accumulator = {directoryMap: new Map(), files: []};
            if (file.isDirectory()) {
                let future = peergos.shared.util.Futures.incomplete();
                that.collectFilesToZip(path, file, path + file.getFileProperties().name, accumulator, future);
                future.thenApply(allFiles => {
                    for(var i = 0; i < allFiles.files.length; i++) {
                        accumulatorList.push(allFiles.files[i]);
                    }
                    that.reduceCollectFilesToZip(index +1, path, files, accumulatorList, futureCollectFiles);
                }).exceptionally(function (throwable) {
                    that.$toast.error(that.failureText(throwable))
                    futureCollectFiles.complete(false);
                })
            } else {
                accumulatorList.push({path: '', file: file});
                that.reduceCollectFilesToZip(index +1, path, files, accumulatorList, futureCollectFiles);
            }
        }
    },
    confirmZipAndDownloadOfFolders(numberOfFoldersSelected, statisticsList, continueFunction, cancelFunction) {
        var folderCount = numberOfFoldersSelected;
        var fileCount = 0;
        var actualSize = 0;
        for(var i = 0; i < statisticsList.length; i++) {
            folderCount = folderCount + statisticsList[i].folderCount;
            fileCount = fileCount + statisticsList[i].fileCount;
            actualSize = actualSize + statisticsList[i].actualSize;
        }
        this.confirm_message=this.translate("DRIVE.CONFIRM.DOWNLOAD.TITLE");
        this.confirm_body=this.translate("DRIVE.CONFIRM.DOWNLOAD.BODY")
            .replace("$FOLDERS", folderCount)
            .replace("$FILES", fileCount)
            .replace("$SIZE", helpers.convertBytesToHumanReadable(actualSize));
        this.confirm_consumer_cancel_func = cancelFunction;
        this.confirm_consumer_func = continueFunction;
        this.showConfirm = true;
    },
    zipAndDownloadFolders(selection) {
        // Carried through the resolution below rather than read again afterwards: a listing
        // refresh landing while a folder is being resolved empties the selection, and starting
        // from an empty one still names an archive and writes a valid, empty zip.
        let files = selection || this.selectedFiles.slice();
        if (files.length == 0)
            return;
        let that = this;
        // The listing hands out lazy wrappers that fill themselves in on demand, and collecting
        // a folder's contents needs the real file. Resolve one and come back, as opening a file
        // does, rather than asking a wrapper for children it does not have.
        let wrapped = files.filter(f => f.isWrapper);
        if (wrapped.length > 0)
            return wrapped[0].getFile().thenApply(f => that.zipAndDownloadFolders(files))
                .exceptionally(t => that.standInFailed(wrapped[0].getName(), t));
        this.showSpinner = true;
        let futureTotalSize = peergos.shared.util.Futures.incomplete();
        let path = this.getPath;
        let statisticsList = [];
        that.reduceTotalSize(0, path, files, 0, statisticsList, futureTotalSize);
        futureTotalSize.thenApply(res => {
            that.showSpinner = false;
            if (res) {
                if (that.isLocalhostAndroid()) {
                    console.log("reflecting zip files");
                    that.reflectZipFiles(files);
                    return;
                }
                that.showSpinner = true;
                var actualSize = 0;
                for(var i = 0; i < statisticsList.length; i++) {
                    actualSize = actualSize + statisticsList[i].actualSize;
                }
                let progress = {
                    show: true,
                    title: that.translate("DRIVE.DOWNLOAD.FOLDERS"),
                    done: 0,
                    max: actualSize,
                    startTime: Date.now(),
                }
                let zipFilename = 'archive-' + that.zipAndDownloadFoldersCount + '.zip';
                that.zipAndDownloadFoldersCount = that.zipAndDownloadFoldersCount + 1;
                let accumulator = {directoryMap: new Map(), files: []};
                let future = peergos.shared.util.Futures.incomplete();
                let allFilesList = [];
                progress.toastId = 'zip-' + zipFilename + '-' + Date.now();
                progress.kind = 'download';
                progress.transfer = transfers.start(progress.toastId, 'download');
                that.$toast({component: ProgressBar,props: progress}, { icon: false , timeout:false, id: progress.toastId, closeButton: false});
                that.reduceCollectFilesToZip(0, path, files, allFilesList, future);
                future.thenApply(res => {
                    that.showSpinner = false;
                    if (res && ! progress.transfer.cancelled) {
                        that.zipFiles(zipFilename, allFilesList, progress).thenApply(res2 => {
                            console.log('zip complete');
                            that.selectedFiles = [];
                        }).exceptionally(function (throwable) {
                            that.$toast.error(that.failureText(throwable))
                        });
                    } else if (! res) {
                        // a folder couldn't be read, and the error says so: nothing will be zipped
                        transfers.finish(progress.transfer);
                        that.$toast.dismiss(progress.toastId);
                    }
                });
            }
        });
    },
	zipAndDownload() {
        // on android the download manager does the streaming, so no service worker is needed
        if (this.isStreamingAvailable || this.isLocalhostAndroid()) {
            if (this.archive != null)
                return this.downloadArchiveFolder();
            this.zipAndDownloadFolder();
        } else {
            this.showToastError(this.translate("DRIVE.ZIP.ERROR"));
        }
    },
	// resolved: the folder, once a stand-in for it has been resolved
	zipAndDownloadFolder(resolved) {
            if (resolved == null && this.selectedFiles.length != 1)
                return;
            this.closeMenu();
            let file = resolved || this.selectedFiles[0];
			let that = this;
			// a row still filling in is a stand-in, which has no folder to list: resolve it and
			// come back, as zipping a selection does
			if (file.isWrapper)
			    return file.getFile().thenApply(f => that.zipAndDownloadFolder(f))
			        .exceptionally(throwable => that.$toast.error(file.getName() + ": " + that.failureText(throwable)));
			this.showSpinner = true;
            this.calculateTotalSize(file, this.getPath).thenApply(statistics => {
                that.showSpinner = false;
                if (statistics.fileCount == 0) {
                    that.$toast(that.translate("DRIVE.EMPTY.FOLDER").replace("$NAME", file.getName()));
                } else {
                    let filename = file.getName();
                    that.confirmZipAndDownloadOfFolder(filename, statistics,
                        () => {
                            that.showConfirm = false;
                            if (that.isLocalhostAndroid()) {
                                console.log("reflecting zip files");
                                that.reflectZipFiles([file]);
                                return;
                            }
                            var progress = {
                                show: true,
                                title: that.translate("DRIVE.DOWNLOAD.FOLDER").replace("$NAME", filename),
                                done: 0,
                                max: statistics.actualSize,
                                startTime: Date.now(),
                            }
                            let zipFilename = filename + '.zip';
                            let accumulator = {directoryMap: new Map(), files: []};
                            let future = peergos.shared.util.Futures.incomplete();

                            that.collectFilesToZip(that.getPath, file,
                                that.getPath + file.getFileProperties().name, accumulator, future);
                            future.thenApply(allFiles => {
                                progress.toastId = 'zip-' + zipFilename + '-' + Date.now();
                                progress.kind = 'download';
                                progress.transfer = transfers.start(progress.toastId, 'download');
                                that.$toast({component: ProgressBar,props: progress}
                                    , { icon: false , timeout:false, id: progress.toastId, closeButton: false});
                                that.zipFiles(zipFilename, allFiles.files, progress).thenApply(res => {
                                    console.log('folder download complete');
                                }).exceptionally(function (throwable) {
                                    that.$toast.error(that.failureText(throwable))
                                });
                            }).exceptionally(function (throwable) {
                                that.$toast.error(that.failureText(throwable))
                            })
                        },
                        () => {
                            that.showConfirm = false;
                        }
                    );
                }
            }).exceptionally(function (throwable) {
                that.showSpinner = false;
                that.$toast.error(that.failureText(throwable))
            });
		},
        confirmZipAndDownloadOfFolder(folderName, statistics, continueFunction, cancelFunction) {
            this.confirm_message=this.translate("DRIVE.CONFIRM.DOWNLOAD.FOLDER.TITLE").replace("$NAME", folderName);
            this.confirm_body=this.translate("DRIVE.CONFIRM.DOWNLOAD.BODY")
                .replace("$FOLDERS", statistics.folderCount)
                .replace("$FILES", statistics.fileCount)
                .replace("$SIZE", helpers.convertBytesToHumanReadable(statistics.actualSize));
            this.confirm_consumer_cancel_func = cancelFunction;
            this.confirm_consumer_func = continueFunction;
            this.showConfirm = true;
        },
		collectFilesToZip(prefix, file, path, accumulator, future) {
			this.walkTree(file, path, (child, childPath, folderPath) => {
				if (! child.getFileProperties().isDirectory)
					accumulator.files.push({path: folderPath.substring(prefix.length), file: child});
			}).thenApply(done => future.complete(accumulator))
				.exceptionally(throwable => {
					future.completeExceptionally(throwable);
					return null;
				});
		},
		// intoFolder names a folder in this directory to upload into, when the
		// files were dropped onto it rather than onto empty space
		dndDrop(evt, intoFolder) {
			evt.preventDefault();
			if (this.archive != null) {
				if (!this.canWriteToArchive()) {
					this.$toast.error(this.translate("DRIVE.ARCHIVE.READONLY"));
					return;
				}
				// dragging something out of the drive and into an archive has nothing to upload
				if (evt.dataTransfer.files == null || evt.dataTransfer.files.length == 0) {
					this.$toast.error(this.translate("DRIVE.ARCHIVE.DROP.FILES"));
					return;
				}
			}
			let entries = evt.dataTransfer.items;
			let allItems = [];
			for (i = 0; i < entries.length; i++) {
				let entry = entries[i].webkitGetAsEntry();
				if (entry != null) {
					allItems.push(entry);
				}
			}
			let allFiles = [];
			if (allItems.length > 0) {
				this.getEntries(allItems, 0, this, allFiles, intoFolder);
			} else if (this.archive != null) {
				// a browser that cannot walk a dropped folder can still hand over plain files
				this.uploadIntoArchive(evt.dataTransfer.files);
			}
		},
		getEntries(items, itemIndex, that, allFiles, intoFolder, unreadable) {
			unreadable = unreadable || [];
			// An entry the browser can't read, such as a folder it may not list or a file gone since
			// the drop, is left out and said so, as a picked file is, rather than the drop doing nothing.
			let leaveOut = function (entry) {
				unreadable.push(entry.fullPath.substring(1) + (entry.isDirectory ? "/" : ""));
				that.getEntries(items, ++itemIndex, that, allFiles, intoFolder, unreadable);
			};
			if (itemIndex < items.length) {
				let item = items[itemIndex];
				if (item.isDirectory) {
					let reader = item.createReader();
					let doBatch = function () {
						reader.readEntries(function (entries) {
							if (entries.length > 0) {
								for (i = 0; i < entries.length; i++) {
									items.push(entries[i]);
								}
								doBatch();
							} else {
								that.getEntries(items, ++itemIndex, that, allFiles, intoFolder, unreadable);
							}
						}, function () { leaveOut(item); });
					};
					doBatch();
				} else {
                    item.file(function (fileEntry) {
                        if (fileEntry.name != '.DS_Store') {
                            fileEntry.directory = (intoFolder == null ? '' : '/' + intoFolder)
                                + that.extractDirectory(item);
                            allFiles.push(fileEntry);
                        }
                        that.getEntries(items, ++itemIndex, that, allFiles, intoFolder, unreadable);
                    }, function () { leaveOut(item); });
				}
			} else {
				if (unreadable.length > 0) {
					let names = unreadable.slice(0, 5).join(", ") + (unreadable.length > 5 ? " +" + (unreadable.length - 5) : "");
					this.$toast.error(this.translate("DRIVE.UPLOAD.UNREADABLE").replace("$NAMES", names), {timeout: false});
				}
				if (this.archive != null) {
					this.uploadIntoArchive(allFiles);
				} else {
					this.processFileUpload(allFiles);
				}
			}
		},
        extractDirectory(file) {
            var path = null;
            if (file.fullPath != null) {
                path = file.fullPath.substring(0, file.fullPath.lastIndexOf('/'));
            }else if (file.webkitRelativePath == null) {
                path = '';
            } else {
                path = file.webkitRelativePath.substring(0, file.webkitRelativePath.lastIndexOf('/'));
            }
            if (path.length == 0) {
                return path;
            }
            return path.startsWith('/') ? path : '/' + path;
        },
        uploadFiles(evt) {
            var files = evt.target.files || evt.dataTransfer.files;
            let that = this;
            if (this.archive != null) {
                this.uploadIntoArchive(files);
                evt.target.value = "";
                return;
            }
            let accumulatedFiles = [];
            let isAndroidDirUpload = this.isLocalhostAndroid()
                && files.length > 0 && files[0].name.indexOf('/') >= 0;
            for(var i = 0; i < files.length; i++) {
                let fileEntry = files[i];
                // On Android, file.name is the full relative path e.g. "Photos/vacation/img.jpg"
                // Set the directory from it and override file.name to just the filename.
                if (isAndroidDirUpload && fileEntry.name.indexOf('/') >= 0) {
                    let lastSlash = fileEntry.name.lastIndexOf('/');
                    let dir = fileEntry.name.substring(0, lastSlash);
                    let filename = fileEntry.name.substring(lastSlash + 1);
                    fileEntry.directory = dir.startsWith('/') ? dir : '/' + dir;
                    Object.defineProperty(fileEntry, 'name', {value: filename, configurable: true});
                } else if (fileEntry.name != '.DS_Store') {
                    fileEntry.directory = that.extractDirectory(fileEntry);
                } else {
                    continue;
                }
                accumulatedFiles.push(fileEntry);
            }
            this.processFileUpload(accumulatedFiles);
        },
        sortFilesByDirectory(files, directoryPath) {
            let that = this;
            let uploadPaths = [];
            let uploadFileLists = [];
            for(var j = 0; j < files.length; j++) {
                var foundDirectoryIndex = -1;
                let file = files[j];
                let uploadDirectoryPath = file.directory.length == 0 ? directoryPath
                    : directoryPath.substring(0, directoryPath.length -1) + file.directory;
                for(var i = 0 ; i < uploadPaths.length; i++) {
                    if (uploadDirectoryPath == uploadPaths[i]) {
                        foundDirectoryIndex = i;
                        break;
                    }
                }
                if (foundDirectoryIndex == -1) {
                    uploadPaths.push(uploadDirectoryPath);
                    uploadFileLists.push([]);
                    foundDirectoryIndex = uploadPaths.length -1;
                }
                let fileUploadList = uploadFileLists[foundDirectoryIndex];
                fileUploadList.push(file);
            }
            let combinedSortedFileList = [];
            for(var i = 0 ; i < uploadPaths.length; i++) {
                uploadFileLists[i].sort(function(a, b){return a.size-b.size});
                combinedSortedFileList = combinedSortedFileList.concat(uploadFileLists[i]);
            }
            return combinedSortedFileList;
        },
        uuid() {
          return '-' + ([1e7]+-1e3+-4e3+-8e3+-1e11).replace(/[018]/g, c =>
            (c ^ crypto.getRandomValues(new Uint8Array(1))[0] & 15 >> c / 4).toString(16)
          );
        },
	processFileUpload(files, retrying, stored) {
            let that = this;
            if (this.currentDir == null) { // it couldn't be opened
                this.$toast.error(this.translate("DRIVE.MISSING.FOLDER"));
                return;
            }
            if (this.refusedOffline())
                return;
            if (this.isSecretLink && !this.currentDir.isWritable()) {
                return;
            }
            if (this.quotaBytes.toString() == '0' && !this.isSecretLink) {
                if (retrying == null) {
                    this.updateQuota(quotaBytes => {
                        if (quotaBytes != null) {
                            that.updateUsage(usageBytes => {
                                that.processFileUpload(files, true);
                            });
                        } else {
                            that.processFileUpload(files, true);
                        }
                    });
                } else {
                    this.$toast.error(this.translate("DRIVE.OFFLINE"), {timeout:false, id: 'upload'})
                }
            } else {
                let isWritableSecretLink = this.isSecretLink && this.currentDir.isWritable();
                let totalSize = 0;
                for(var i=0; i < files.length; i++) {
                    totalSize += (files[i].size + (4096 - (files[i].size % 4096)));
                }
                if (!isWritableSecretLink && Number(that.quotaBytes.toString()) < totalSize) {
                    let errMsg = "File upload operation exceeds total space\n" + "Please upgrade to get more space";
                    that.$toast.error(errMsg, {timeout:false, id: 'upload'})
                } else {
                    let spaceAfterOperation = that.checkAvailableSpace(totalSize) + (stored || 0);
                    if (!isWritableSecretLink && spaceAfterOperation < 0 && stored == null
                            && this.currentDir.getOwnerName() == this.context.username) {
                        // an upload of the same file to the same place that was interrupted resumes,
                        // and what it stored is in the usage already
                        let dir = this.getPath;
                        let paths = files.map(f => (dir + f.directory + '/' + f.name).split('/').filter(n => n.length > 0).join('/'));
                        this.context.getStoredOfInterruptedUploads(paths, files.map(f => f.size))
                            .thenApply(s => Number(s.toString()))
                            .exceptionally(t => { console.log(t); return 0; })
                            // the usage shown may predate those bytes, and a folder left meanwhile holds none of them
                            .thenApply(s => that.updateUsage(() => that.processFileUpload(files, retrying, that.getPath == dir ? s : 0)));
                        return;
                    }
                    if (!isWritableSecretLink && spaceAfterOperation < 0) {
                        let errMsg = this.sharedFolderFree != null ?
                            this.translate("DRIVE.UPLOAD.SHARED.SPACE.ERROR").replace("$SPACE", this.sharedFolderFreeText) :
                            this.translate("DRIVE.UPLOAD.SPACE.ERROR").replace("$SPACE",  helpers.convertBytesToHumanReadable('' + -spaceAfterOperation));
                        that.$toast.error(errMsg, {timeout:false, id: 'upload'})
                    } else {
                        //resetting .value tricks browser into allowing subsequent upload of same file(s)
                        document.getElementById('uploadFileInput').value = "";
                        document.getElementById('uploadDirectoriesInput').value = "";
                        let name = 'bulkUpload-' + this.uuid();
                        let title = this.translate("DRIVE.UPLOAD.TITLE");
                        let sortedFiles = this.sortFilesByDirectory(files, this.getPath);
                        let progress = {
                            title: title,
                            kind: 'upload',
                            done:0,
                            max:totalSize * 2,
                            name:name,
                            current: 0,
                            total: files.length,
                            started: 0,
                            startTime: Date.now(),
                        };
                        let transfer = transfers.start(name, 'upload');
                        that.$toast(
                            {component: ProgressBar,props:  progress} ,
                            { icon: false , timeout:false, id: name, closeButton: false})
                        let uploadDirectoryPath = that.getPath;
                        const uploadParams = {
                            applyReplaceToAll: false,
                            replaceFile: false,
                            directoryPath: uploadDirectoryPath,
                            uploadPaths: [],
                            fileUploadProperties: [],
                            prepared: [],
                            replaceAnswers: {},
                            triggerRefresh: false,
                            progress: progress,
                            name: name,
                            title: title,
                            lastTitle: title,
                            lastSubtitle: '',
                            transfer: transfer,
                        }
                        uploadParams.progressInterval = setInterval(() => {
                            const stats = helpers.formatTransferStats(uploadParams.progress.done, uploadParams.progress.max, uploadParams.progress.startTime);
                            that.$toast.update(name, {
                                content: {
                                    component: ProgressBar,
                                    props: {
                                        title: uploadParams.lastTitle,
                                        subtitle: uploadParams.lastSubtitle,
                                        stats: stats,
                                        kind: 'upload',
                                        done: uploadParams.progress.done,
                                        max: uploadParams.progress.max,
                                        current: uploadParams.progress.current,
                                        total: uploadParams.progress.total,
                                        started: uploadParams.progress.started
                                    }
                                }
                            });
                        }, 1000);
                        let prepareFuture = peergos.shared.util.Futures.incomplete();
                        let previousDirectoryHolder = {
                            fileWrapper: null,
                            path: ''
                        };
                        that.reduceAllUploads(0, sortedFiles, prepareFuture, uploadParams, previousDirectoryHolder);
                        prepareFuture.thenApply(preparationDone => {
                            if (transfer.cancelled) {
                                clearInterval(uploadParams.progressInterval);
                                return;
                            }
                            that.bulkUpload(uploadParams).thenApply(res => {
                                console.log("upload complete");
                            });
                        });
                    }
                }
            }
        },
        bulkUpload: function(uploadParams) {
            let that = this;
            let uploadFuture = peergos.shared.util.Futures.incomplete();
            if (uploadParams.uploadPaths.length == 0) {
                uploadFuture.complete(true);
            } else {
                let folderUPList = [];
                for(var i = 0 ; i <  uploadParams.uploadPaths.length; i++) {
                    let relativePath = uploadParams.uploadPaths[i].substring(uploadParams.directoryPath.length);
                    let pathList = peergos.client.JsUtil.asList(relativePath.split('/').filter(n => n.length > 0));
                    let filePropsList = peergos.client.JsUtil.asList(uploadParams.fileUploadProperties[i]);
                    let folderUP = new peergos.shared.user.fs.FileWrapper.FolderUploadProperties(pathList, filePropsList);
                    folderUPList.push(folderUP);
                }
                let commitContext = {
                    completed: false
                }
                var commitWatcher = callbacks.supplier(function() {
                    if (uploadParams.triggerRefresh) {
                        uploadParams.triggerRefresh = false;
                        if (!that.isSecretLink) {
                            that.context.getSpaceUsage(false).thenApply(u => {
                                that.$store.commit('SET_USAGE', u);
                });
                            }
                            that.updateCurrentDirectory();
                        }
                        if (!commitContext.completed && uploadParams.progress.current >= uploadParams.progress.total) {
                            commitContext.completed = true;
                            let title = that.translate("DRIVE.UPLOAD.COMPLETE");
                            that.addUploadProgressMessage(uploadParams, title, '', '', '', true);
                        }
                        return true;
                    });

                let folderStream = peergos.client.JsUtil.asList(folderUPList).stream();
                let resumeFileUpload = f => peergos.shared.util.Futures.of(false);
                let replaceFileUpload = function(path) {
                    let future = peergos.shared.util.Futures.incomplete();
                    let lastSlashIdx = path.lastIndexOf('/');
                    let filename = path.substring(lastSlashIdx + 1);
                    if (uploadParams.applyReplaceToAll) {
                        future.complete(uploadParams.replaceFile);
                    } else if (path in uploadParams.replaceAnswers) {
                        future.complete(uploadParams.replaceAnswers[path]);
                    } else {
                        future.thenApply(answer => uploadParams.replaceAnswers[path] = answer);
                        // cancelling while the question is up answers it, so the upload can stop
                        if (uploadParams.transfer != null) {
                            uploadParams.transfer.onCancel(() => {
                                if (that.showReplace && that.replace_message.indexOf(filename) >= 0)
                                    that.showReplace = false;
                                future.complete(false);
                            });
                        }
                        that.confirmReplaceFile({name: filename},
                            (applyToAll) => {
                                uploadParams.applyReplaceToAll = applyToAll;
                                uploadParams.replaceFile = false;
                                that.showReplace = false;
                                future.complete(false);
                            },
                            (applyToAll) => {
                                uploadParams.applyReplaceToAll = applyToAll;
                                uploadParams.replaceFile = true;
                                that.showReplace = false;
                                future.complete(true);
                            }
                        );
                    }
                    return future;
                }
                let transfer = uploadParams.transfer;
                let checked = false;
                // Anything that stops an upload before it starts ends up here: the folder
                // moved or deleted by another session since these files were chosen, or the
                // lookup failing outright. Left alone the progress bar ticks on over an
                // upload that will never happen, and the future never settles.
                let uploadUnavailable = function(message) {
                    transfers.finish(transfer);
                    clearInterval(uploadParams.progressInterval);
                    that.$toast.dismiss(uploadParams.progress.name);
                    that.errorTitle = that.translate("DRIVE.UPLOAD.ERROR");
                    that.errorBody = message;
                    that.showError = true;
                    uploadFuture.complete(false);
                };
                this.context.getByPath(uploadParams.directoryPath).thenApply(uploadDir => {
                    // resolved and empty is not the same as failed, and it is what a folder
                    // that has gone looks like from here
                    let dir = uploadDir != null && uploadDir.isPresent() ? uploadDir.ref : null;
                    if (dir == null) {
                        uploadUnavailable(that.translate("DRIVE.MISSING.FOLDER"));
                        return null;
                    }
                    dir.uploadSubtree(folderStream, that.getMirrorBatId(dir), that.context.network,
                        that.context.crypto, that.context.getTransactionService(),
                        f => resumeFileUpload(f),
                        f => replaceFileUpload(f),
                        commitWatcher,
                        transfer != null ? transfer.isCancelled : transfers.never).thenApply(res => {
                            transfers.finish(transfer);
                            // The watcher below says "complete" once every file's bytes are
                            // through, which a file that was skipped because it is already
                            // there never reaches - and the same message is what takes the
                            // progress bar down. Said here too, the bar cannot outlive the
                            // upload it reports on.
                            if (! commitContext.completed) {
                                commitContext.completed = true;
                                that.addUploadProgressMessage(uploadParams,
                                    that.translate("DRIVE.UPLOAD.COMPLETE"), '', '', '', true);
                            }
                            uploadFuture.complete(true);
                    }).exceptionally(function failed(throwable) {
                        if (! checked) {
                            checked = true;
                            that.leaveOutUnreadable(uploadParams).catch(() => false).then(again => again ?
                                that.bulkUpload(uploadParams).thenApply(res => uploadFuture.complete(res)) :
                                failed(throwable));
                            return;
                        }
                        transfers.finish(transfer);
                        clearInterval(uploadParams.progressInterval);
                        if (transfers.isCancelled(transfer)) {
                            // whatever finished before the cancel is in the folder now
                            that.updateCurrentDirectory();
                            that.updateUsage();
                            uploadFuture.complete(false);
                            return;
                        }
                        that.errorTitle = that.translate("DRIVE.UPLOAD.ERROR");
                        let message = throwable.getMessage();
                        // the owner of a shared folder has limited its space, which says nothing about our own quota
                        that.errorBody = message != null && message.includes("Storage quota reached for this shared folder") ?
                            that.translate("DRIVE.UPLOAD.SHARED.FULL") : message;
                        that.updateSharedFolderSpace();
                        that.showError = true;
                        that.$toast.clear();
                        uploadFuture.complete(false);
                    });
                    return null;
                // this also catches whatever the callback above throws, which is not always
                // a java throwable
                }).exceptionally(function (throwable) {
                    uploadUnavailable(that.cleanError(that.errText(throwable)));
                    return null;
                });
            }
            return uploadFuture;
        },
        // whoever asked is told the question went, however it went: closed by its X, Escape or a
        // click beside it is no answer, and something may be waiting on one
        confirmHidden() {
            this.showConfirm = false;
            let onHide = this.confirm_on_hide;
            this.confirm_on_hide = null;
            if (onHide != null)
                onHide();
        },
        confirmMove() {
            var future = peergos.shared.util.Futures.incomplete();;
            // Asked part way through a move, whose spinner is up and drawn over dialogs, so it is
            // down while asking. The move holds its writer's other writes until it has an answer,
            // so closing the question keeps access as it is, which loses nothing.
            let spinning = this.showSpinner;
            this.showSpinner = false;
            let answered = false;
            let answer = keep => {
                if (answered)
                    return;
                answered = true;
                this.showSpinner = spinning;
                future.complete(keep);
            };
            this.confirm_message=this.translate("DRIVE.MOVE.ACCESS.TITLE");
            this.confirm_body=this.translate("DRIVE.MOVE.ACCESS.BODY");
            this.confirm_consumer_cancel_func = () => answer(false);
            this.confirm_consumer_func = () => answer(true);
            // a turn later: Yes and No hide the question before they answer, so theirs comes first
            this.confirm_on_hide = () => setTimeout(() => answer(true));
            this.showConfirm = true;
            return future;
        },
        confirmResumeFileUpload(filename, folderPath, confirmFunction, cancelFunction) {
            this.confirm_message=this.translate("DRIVE.UPLOAD.RESUME.TITLE");
            this.confirm_body=this.translate("DRIVE.UPLOAD.RESUME.BODY")
                .replace("$NAME", filename)
                .replace("$PATH", folderPath);
            this.confirm_consumer_cancel_func = cancelFunction;
            this.confirm_consumer_func = confirmFunction;
            this.showConfirm = true;
        },
        reduceAllUploads: function(index, files, future, uploadParams, previousDirectoryHolder) {
            let that = this;
            if (transfers.isCancelled(uploadParams.transfer)) {
                future.complete(false);
            } else if (index == files.length) {
                if (uploadParams.progress.total == 0) {
                    that.addUploadProgressMessage(uploadParams, that.translate("DRIVE.UPLOAD.EMPTY"), '', '', '', true);
                }
                future.complete(true);
            } else {
                this.uploadFile(files[index], uploadParams, previousDirectoryHolder).exceptionally(t => {
                    // cancelled while it was being read, which is no fault of the file's
                    if (transfers.isCancelled(uploadParams.transfer))
                        return false;
                    // A file that could not be prepared, most often because it can no longer be read
                    // (gone, moved or locked since it was picked), is left out and said so, in one
                    // message per upload, rather than stopping the whole upload unseen.
                    console.log(t);
                    that.leaveOut(files[index], uploadParams);
                    return false;
                }).thenApply(result => {
                    that.reduceAllUploads(index+1, files, future, uploadParams, previousDirectoryHolder);
                });
            }
        },
        leaveOut(file, uploadParams) {
            uploadParams.progress.total -= 1;
            uploadParams.progress.max -= (file.size + (4096 - (file.size % 4096))) * 2;
            let skipped = uploadParams.unreadable = (uploadParams.unreadable || []).concat(file.name);
            let names = skipped.slice(0, 5).join(", ") + (skipped.length > 5 ? " +" + (skipped.length - 5) : "");
            this.$toast.error(this.translate("DRIVE.UPLOAD.UNREADABLE").replace("$NAMES", names),
                {timeout: false, id: uploadParams.name + "-unreadable"});
        },
        /** An upload stops at a file gone since it was read for its hash. That one, and any other gone
         *  with it, is left out and the rest made ready to go again, where what is there already is
         *  skipped by its hash. False if a file that can't be read isn't what stopped it.
         */
        leaveOutUnreadable(uploadParams) {
            let last = uploadParams.sending;
            uploadParams.sending = null;
            // by its last byte, as one cut shorter can still be read from the start
            let isUnreadable = entry => entry.file.slice(Math.max(0, entry.file.size - 1), entry.file.size).arrayBuffer()
                .then(end => end.byteLength != Math.min(1, entry.file.size), () => true);
            if (last == null || last.finished || transfers.isCancelled(uploadParams.transfer))
                return Promise.resolve(false);
            return isUnreadable(last).then(gone => {
                if (! gone)
                    return false;
                let unsent = uploadParams.prepared.filter(entry => ! entry.finished);
                return unsent.reduce((before, entry) => before.then(() => isUnreadable(entry)).then(gone => {
                    // the last is known to be, whatever it says now, so no two tries send the same files
                    if (! gone && entry != last)
                        return;
                    entry.folder.splice(entry.folder.indexOf(entry.fup), 1);
                    uploadParams.prepared.splice(uploadParams.prepared.indexOf(entry), 1);
                    this.leaveOut(entry.file, uploadParams);
                }), Promise.resolve()).then(() => {
                    uploadParams.prepared.forEach(entry =>
                        Object.assign(entry, {done: 0, finished: false, lastUpdate: false, counted: false}));
                    Object.assign(uploadParams.progress, {done: 0, current: 0, started: 0});
                    return true;
                });
            });
        },
        getUploadDirectory(previousDirectoryHolder, directoryPath, file) {
            let future = peergos.shared.util.Futures.incomplete();
            let uploadDirectoryPath = file.directory.length == 0 ? directoryPath
                : directoryPath + file.directory.substring(1);
            if (previousDirectoryHolder.path == uploadDirectoryPath) {
                    future.complete(previousDirectoryHolder.fileWrapper);
            } else {
                this.context.getByPath(uploadDirectoryPath).thenApply(function (optDir) {
                    previousDirectoryHolder.path = uploadDirectoryPath;
                    previousDirectoryHolder.fileWrapper = optDir.ref;
                    future.complete(optDir.ref);
                });
            }
            return future;
        },
        uploadFile: function(file, uploadParams, previousDirectoryHolder) {
            let that = this;
            let future = peergos.shared.util.Futures.incomplete();
            this.getUploadDirectory(previousDirectoryHolder, uploadParams.directoryPath, file).thenApply(function (updatedDir) {
                that.uploadFileJS(file, false, future, uploadParams);
            });
            return future;
        },
		confirmReplaceFile(file, cancelFn, replaceFn) {
			this.showSpinner = false;
		    this.replace_message = this.translate("DRIVE.UPLOAD.EXISTS")
                        .replace("$NAME", file.name);
			this.replace_body = this.translate("DRIVE.UPLOAD.REPLACE");
			this.replace_consumer_cancel_func = cancelFn;
			this.replace_consumer_func = replaceFn;
			this.replace_showApplyAll = true;
			this.showReplace = true;
		},
		formatTitle(text) {
            let width = 32;
            return text.length > width ? text.substring(0, width-3) + '... ' : text;
		},
		uploadFileJS(file, overwriteExisting, future, uploadParams) {
            let that = this;
            let updater = {
                done:0,
                max:file.size * 2,
                finished:false,
                lastUpdate: false,
                counted: false
            };
            let thumbnailOffset = 20 * 1024;
            let updateProgressBar = function(len){
                let firstUpdate = updater.done == 0;
                // its share of the batch's max, as processFileUpload counted it, is the bar's to fill now
                if (!updater.counted) {
                    updater.counted = true;
                    uploadParams.progress.started += (file.size + (4096 - (file.size % 4096))) * 2;
                }
                updater.done += (len.value_0 * 2);
                uploadParams.progress.done += (len.value_0 * 2);
                if (!updater.finished && updater.done >= (updater.max + thumbnailOffset)) {
                    updater.finished = true;
                    uploadParams.progress.current  = uploadParams.progress.current + 1;
                    uploadParams.triggerRefresh = true;
                }
                let encryptingMsg = that.translate("DRIVE.UPLOAD.TITLE.ENCRYPTING");
                let uploadingMsg = that.translate("DRIVE.UPLOAD.TITLE.UPLOADING");
                var process = updater.done > (updater.max /2) ? uploadingMsg : encryptingMsg;
                let title = '[' + uploadParams.progress.current + '/' + uploadParams.progress.total + '] ' + process;
                // whatever draws the toast next shows these, so a file through on its first report counts
                // too. A report of nothing, which a file already through gets as its blocks are committed,
                // even after the last word, has nothing to add.
                if (len.value_0 > 0) {
                    uploadParams.lastTitle = title;
                    uploadParams.lastSubtitle = that.formatTitle(file.name);
                }
                if (!firstUpdate && !updater.lastUpdate) {
                    if (updater.finished) {
                        updater.lastUpdate = true;
                    }
                    const stats = helpers.formatTransferStats(uploadParams.progress.done, uploadParams.progress.max, uploadParams.progress.startTime);
                    that.addUploadProgressMessage(uploadParams, title, that.formatTitle(file.name), stats, file.directory, false);
                }
            };
            var foundDirectoryIndex = -1;
            let uploadDirectoryPath = file.directory.length == 0 ? uploadParams.directoryPath
                : uploadParams.directoryPath.substring(0, uploadParams.directoryPath.length -1) + file.directory;
            for(var i = 0 ; i < uploadParams.uploadPaths.length; i++) {
                if (uploadDirectoryPath == uploadParams.uploadPaths[i]) {
                    foundDirectoryIndex = i;
                    break;
                }
            }
            if (foundDirectoryIndex == -1) {
                uploadParams.uploadPaths.push(uploadDirectoryPath);
                uploadParams.fileUploadProperties.push([]);
                foundDirectoryIndex = uploadParams.uploadPaths.length -1;
            }
            let reader = new browserio.JSFileReader(file);
            let java_reader = new peergos.shared.user.fs.BrowserFileReader(reader);
            let jsModifiedDate = new Date(file.lastModified);
            let utcJsModifiedDate = Date.UTC(jsModifiedDate.getUTCFullYear(), jsModifiedDate.getUTCMonth(),
                            jsModifiedDate.getUTCDate(), jsModifiedDate.getUTCHours(),
                            jsModifiedDate.getUTCMinutes(), jsModifiedDate.getUTCSeconds(), jsModifiedDate.getMilliseconds());
            let fileModifiedDateTime = peergos.client.JsUtil.fromUtcMillis(utcJsModifiedDate);
            // once the upload is cancelled the rest of the file is not read for its hash
            let isCancelled = () => transfers.isCancelled(uploadParams.transfer);
            peergos.shared.user.fs.HashTree.buildParallel(x => new peergos.shared.user.fs.BrowserFileReader(new browserio.JSFileReader(file, isCancelled)), (file.size - (file.size % Math.pow(2, 32))) / Math.pow(2, 32),
            file.size, peergos.shared.user.fs.FileProperties.chunkSizeForNewFiles(), that.context.crypto.hasher, 8).thenCompose(function(hashtree) {

                return java_reader.reset().thenApply(function(resetReader) {
                    // a file replacing another is read from where the reader stands, which after a first try is its end
                    let sendReader = callbacks.supplier(() => { uploadParams.sending = updater; reader.reset(); return resetReader; });
                    let fup = new peergos.shared.user.fs.FileWrapper.FileUploadProperties(file.name, sendReader,
                        (file.size - (file.size % Math.pow(2, 32))) / Math.pow(2, 32), file.size, java.util.Optional.of(fileModifiedDateTime), java.util.Optional.of(hashtree), false,
                        overwriteExisting ? true : false, updateProgressBar);

                    let fileUploadList = uploadParams.fileUploadProperties[foundDirectoryIndex];
                    fileUploadList.push(fup);
                    uploadParams.prepared.push(Object.assign(updater, {file: file, fup: fup, folder: fileUploadList}));
                    future.complete(true);
                });
            }).exceptionally(function(t){future.completeExceptionally(t)})
		},
        addUploadProgressMessage: function(uploadParams, title, subtitle, stats, directory, finalCall) {
            let that = this;
            // the refresh shows the last word too, rather than bring back the last file's title
            if (finalCall && uploadParams.lastTitle != null) {
                uploadParams.lastTitle = title;
                uploadParams.lastSubtitle = subtitle;
            }
            function update(message, conversationId) {
                let future = peergos.shared.util.Futures.incomplete();
                setTimeout( () => {
                    // An upload's updates wait their turn behind each other, and by then the title
                    // one was queued with is old, beside a percentage read now. So it shows the
                    // latest, as the once-a-second refresh does. A move or copy keeps its own.
                    let latest = !finalCall && uploadParams.lastTitle != null;
                    that.$toast.update(uploadParams.name,
                    {content:
                        {
                            component: ProgressBar,
                            props:  {
                            title: latest ? uploadParams.lastTitle : title,
                            subtitle: latest ? uploadParams.lastSubtitle : subtitle,
                            stats: latest ? helpers.formatTransferStats(uploadParams.progress.done,
                                uploadParams.progress.max, uploadParams.progress.startTime) : stats,
                            kind: 'upload',
                            done: uploadParams.progress.done,
                            max: uploadParams.progress.max,
                            current: uploadParams.progress.current,
                            total: uploadParams.progress.total,
                            started: uploadParams.progress.started
                            },
                        }
                    });
                    future.complete(true);
                }, that.progressBarUpdateFrequency);
                return future;
            }
            let command = {
                func: () => update(),
                path: title + '-' + directory + '-' + subtitle,
            };
            this.drainProgressBarQueue(uploadParams, command, finalCall, false);
        },
        reduceProgressBarUpdates: function(uploadParams, future, finalCall) {
            let that = this;
            let queueCopy = this.uploadProgressQueue.entries.slice();
            let command = queueCopy.shift();
            if (command == null) {
                if (finalCall) {
                    clearInterval(uploadParams.progressInterval);
                    setTimeout(() => that.$toast.dismiss(uploadParams.progress.name), 1000);
                }
                future.complete(true);
            } else {
                try {
                    let newQueue = [];
                    for(var i=0;i < queueCopy.length; i++) {
                        let entry = queueCopy[i];
                        if (command.path == entry.path) {
                            command = entry;
                        } else {
                            newQueue.push(entry);
                        }
                    }
                    this.uploadProgressQueue.entries = newQueue;
                    command.func().thenApply(function(res){
                        that.reduceProgressBarUpdates(uploadParams, future, finalCall);
                    });
                } catch(ex) {
                    future.complete(true);
                }
            }
            return future;
        },
        drainProgressBarQueue: function(uploadParams, newCommand, finalCall, repeated) {
            if (!repeated) {
                this.uploadProgressQueue.entries.push(newCommand);
            }
            let that = this;
            if (!that.executingUploadProgressCommands) {
                that.executingUploadProgressCommands = true;
                let future = peergos.shared.util.Futures.incomplete();
                that.reduceProgressBarUpdates(uploadParams, future, finalCall);
                future.thenApply(res => {
                    that.executingUploadProgressCommands = false;
                });
            } else {
                if (finalCall) {
                    setTimeout(() => that.drainProgressBarQueue(uploadParams, newCommand, finalCall, true), 1000);
                }
            }
        },
		toggleFeedbackForm() {
			this.showFeedbackForm = !this.showFeedbackForm;
			// this.clearTabNavigation();
		},

		popConversation(msgId) {
			if (msgId != null) {
				for (var i = 0; i < this.conversationMonitors.length; i++) {
					let currentMessage = this.conversationMonitors[i];
					if (currentMessage.id == msgId) {
						this.conversationMonitors.splice(i, 1);
						break;
					}
				}
			}
		},

		getMessage(msgId) {
			if (msgId != null) {
				//linear scan
				for (var i = 0; i < this.messageMonitors.length; i++) {
					let currentMessage = this.messageMonitors[i];
					if (currentMessage.id == msgId) {
						return this.messageMonitors[i];
					}
				}
			}
			return null;
		},

		copyMultiSelect() {
			if (this.selectedFiles.length < 1)
				return;
			// one entry of a zip, which is pasted by unpacking it
			if (this.archive != null)
				return this.copy();
			let files = this.selectedFiles.slice();
			this.clipboard = {};
			this.clipboardMultiSelect = {
				fileTreeNodes: files,
				op: "copy",
				path: this.getPath
			};
		},

		cutMultiSelect() {
			if (this.selectedFiles.length < 1)
				return;
			let files = this.selectedFiles.slice();
			this.clipboard = {};
			this.clipboardMultiSelect = {
				parent: this.currentDir,
				fileTreeNodes: files,
				op: "cut",
				path: this.getPath
			};
		},

        copy() {
            if (this.selectedFiles.length != 1)
                return;
            var file = this.selectedFiles[0];
            this.clipboardMultiSelect = null;
            this.clipboard = {
                fileTreeNode: file,
                op: "copy",
                path: this.getPath,
                archiveCopy: file.isArchiveEntry ? {archive: this.archive, entry: file.entry} : null
            };
            this.selectedFiles=[];
            this.closeMenu();
            if (file.isArchiveEntry)
                this.$toast(this.translate("DRIVE.ARCHIVE.COPIED").replace("$NAME", file.getName()));
        },

        cut() {
            if (this.selectedFiles.length != 1)
                return;
            var file = this.selectedFiles[0];

            this.clipboardMultiSelect = null;
            this.clipboard = {
                parent: this.currentDir,
                fileTreeNode: file,
                op: "cut",
                path: this.getPath
            };
            this.closeMenu();
        },

        reduceMove(index, path, parent, target, fileTreeNodes, multiSelectParams, future) {
            let that = this;
            if (index == fileTreeNodes.length) {
                let title = that.translate("DRIVE.MOVING.COMPLETE");
                that.addUploadProgressMessage(multiSelectParams, title, '', '', '', true);
                future.complete(true);
            } else {
                let fileTreeNode = fileTreeNodes[index];
                let name = fileTreeNode.getFileProperties().name;
                let filePath = peergos.client.PathUtils.toPath(path, name);
                target.getLatest(this.context.network).thenCompose(updatedTarget =>
                    parent.getLatest(that.context.network).thenCompose(updatedParent =>
                        fileTreeNode.getLatest(that.context.network)
                        .thenCompose(updatedFile => updatedFile.moveTo(updatedTarget, updatedParent, filePath, that.context, callbacks.supplier(() => that.confirmMove()))).thenApply(() => {
                            multiSelectParams.progress.done += 1;
                            let title = '[' + multiSelectParams.progress.done + '/' + multiSelectParams.progress.max + '] '
                                + multiSelectParams.title;
                            that.addUploadProgressMessage(multiSelectParams, title, '', '', '', false);
                            that.updateCurrentDirectory(null , () => {
                                that.showSpinner = true;
                                that.reduceMove(index + 1, path, updatedParent, updatedTarget, fileTreeNodes, multiSelectParams, future);
                            });
                        }))).exceptionally(function (throwable) {
                            that.updateCurrentDirectory(null , () => {
                                that.errorTitle = that.translate("DRIVE.MOVE.ERROR").replace("$NAME", name);
                                that.errorBody = throwable.getMessage() || that.failureText(throwable);
                                that.showError = true;
                                future.complete(false);
                            });
                        });
            }
        },
        reduceCopy(index, fileTreeNodes, target, multiSelectParams, future) {
            let that = this;
            if (index == fileTreeNodes.length) {
                let title = that.translate("DRIVE.COPYING.COMPLETE");
                that.addUploadProgressMessage(multiSelectParams, title, '', '', '', true);
                future.complete(true);
            } else {
                let fileTreeNode = fileTreeNodes[index];
                target.getLatest(this.context.network).thenCompose(updatedTarget =>
                    fileTreeNode.copyTo(updatedTarget, that.context).thenApply(function () {
                        multiSelectParams.progress.done += 1;
                        let title = '[' + multiSelectParams.progress.done + '/' + multiSelectParams.progress.max + '] '
                            + multiSelectParams.title;
                        that.addUploadProgressMessage(multiSelectParams, title, '', '', '', false);
                        that.updateUsage(usageBytes => {
                            that.updateCurrentDirectory(null , () => {
                                that.showSpinner = true;
                                that.reduceCopy(index + 1, fileTreeNodes, updatedTarget, multiSelectParams, future)
                            });
                        });
                    })).exceptionally(function (throwable) {
                        that.updateCurrentDirectory(null , () => {
                            that.errorTitle = that.translate("DRIVE.COPY.ERROR").replace("$NAME", fileTreeNode.getFileProperties().name);
                            that.errorBody = throwable.getMessage() || that.failureText(throwable);
                            that.showError = true;
                            future.complete(false);
                        });
                    });
            }
        },
        reduceSizeCalculation(index, path, fileTreeNodes, accumApparentSize, sizeFuture) {
            let that = this;
            if (index == fileTreeNodes.length) {
                sizeFuture.complete(true);
            } else {
                let fileTreeNode = fileTreeNodes[index];
                this.calculateTotalSize(fileTreeNode, path).thenApply(statistics => {
                    let updatedAccumApparentSize = accumApparentSize + statistics.apparentSize;
                    if (Number(that.quotaBytes.toString()) < updatedAccumApparentSize) {
                        let errMsg = that.translate("DRIVE.COPY.TOTAL.SPACE.ERROR");
                        that.$toast.error(errMsg, {timeout:false});
                        that.showSpinner = false;
                        sizeFuture.complete(false);
                    } else {
                        let spaceAfterOperation = that.checkAvailableSpace(updatedAccumApparentSize);
                        if (spaceAfterOperation < 0) {
                            let errMsg = that.translate("DRIVE.COPY.SPACE.ERROR")
                                .replace("$SPACE", helpers.convertBytesToHumanReadable('' + -spaceAfterOperation));
                            that.$toast.error(errMsg, {timeout:false})
                            that.showSpinner = false;
                            sizeFuture.complete(false);
                        } else {
                            that.reduceSizeCalculation(index + 1, path, fileTreeNodes, updatedAccumApparentSize, sizeFuture);
                        }
                    }
                }).exceptionally(throwable => {
                    // the space they need couldn't be counted, so nothing is copied
                    that.showSpinner = false;
                    that.$toast.error(that.failureText(throwable), {timeout:false});
                    sizeFuture.complete(false);
                    return null;
                });
            }
        },
        isPasteToFolderAvailable(chosen) {
            if (this.currentDir == null)
                return false;

            if (typeof (this.clipboard) == undefined || this.clipboard == null || this.clipboard.op == null || typeof (this.clipboard.op) == "undefined")
                return false;

            if (chosen.length > 1)
                return false;
            var target = chosen.length == 1 ? chosen[0] : this.currentDir;

            if (target == null) {
                return false;
            }

            if (this.clipboard.fileTreeNode != null && this.clipboard.fileTreeNode.samePointer(target)) {
                return false;
            }
            // what was cut in the folder on screen is there already
            if (chosen.length == 0 && this.clipboard.op == "cut" && this.clipboard.path == this.getPath)
                return false;

            return target.isWritable() && target.isDirectory();
        },
        pasteToFolder(e) {
            // the header's Paste is for the folder on screen, not for one whose menu was opened and left
            if (! this.picking)
                this.selectedFiles = [];
            if (this.archive != null) {
                this.pasteIntoArchive();
                return;
            }
            if (this.isPasteToFolderMultiSelectAvailable(this.currentDir)) {
                this.pasteMultiSelect(e, null, this.currentDir);
            } else {
                this.paste(e);
            }
        },
		pasteMultiSelect(e, retrying, pasteTarget, pasted) {
			var target = pasteTarget || this.multiSelectTargetFolder;
            if (target == null) {
                return;
            }
			var that = this;
			if (!target.isDirectory() || this.refusedOffline()) {
			    return;
            }
            let clipboard = pasted || this.clipboardMultiSelect;
            if (typeof (clipboard) == undefined || clipboard.op == null)
                return;
            // the folder pasted into can still be loading, too
            let standIn = target.isWrapper ? target : clipboard.fileTreeNodes.find(f => f.isWrapper);
            if (standIn != null) {
                // already now, as below: pressed again during the lookup, Paste pasted everything twice
                this.closePasteMenu();
                that.showSpinner = true;
                standIn.getFile().thenApply(file => {
                    that.showSpinner = false;
                    clipboard.fileTreeNodes = clipboard.fileTreeNodes.map(f => f === standIn ? file : f);
                    that.pasteMultiSelect(e, retrying, standIn === target ? file : target, clipboard);
                }).exceptionally(t => {
                    that.showSpinner = false;
                    return that.standInFailed(standIn.getName(), t);
                });
                return;
            }
            for(var i=0; i < clipboard.fileTreeNodes.length; i++) {
                let fileTreeNode = clipboard.fileTreeNodes[i];
                if (fileTreeNode.samePointer(target)) {
                    that.$toast.error(that.translate("DRIVE.PASTE.LOCATION.SAME"), {timeout:false})
                    return;
                }
            }
            this.closePasteMenu();
            that.showSpinner = true;
            let name = 'multiselect-' + this.uuid();
            let title = clipboard.op == "cut" ?
                this.translate("DRIVE.MOVING.TITLE") : this.translate("DRIVE.COPYING.TITLE");
            // a copy that stopped goes on from there in the same folder, and into another one goes all of it
            let from = clipboard.stoppedIn == target.toLink() ? clipboard.stoppedAt : 0;
            let progress = {
                title: title,
                done:from,
                max:clipboard.fileTreeNodes.length,
                name:name,
            };
            that.$toast(
                {component: ProgressBar,props:  progress} ,
                { icon: false , timeout:false, id: name})
            const multiSelectParams = {
                progress: progress,
                name: name,
                title: title
            }
            if (clipboard.op == "cut") {
                let future = peergos.shared.util.Futures.incomplete();
                // where the items were cut from, not the folder they are pasted into: the move's
                // guard against a folder going into itself, and its shares, are looked up by it
                let fromPath = clipboard.path.split('/').filter(n => n.length > 0);
                this.reduceMove(0, fromPath, clipboard.parent, target, clipboard.fileTreeNodes, multiSelectParams, future);
                future.thenApply(res => {
                    that.showSpinner = false;
                    if (res) {
                        clipboard.op = null;
                        that.selectedFiles = [];
                    } else {
                        // the move stopped at an item, and the error dialog says which: another Paste goes on from it
                        clipboard.fileTreeNodes = clipboard.fileTreeNodes.slice(progress.done);
                        that.$toast.dismiss(name);
                    }
                });
            } else if (clipboard.op == "copy") {
                if (this.quotaBytes.toString() == '0') {
                    // nothing is copied by this call: a retry puts up a progress toast of its own
                    that.$toast.dismiss(name);
                    if (retrying == null) {
                        this.updateQuota(quotaBytes => {
                            if (quotaBytes != null) {
                                that.updateUsage(usageBytes => {
                                    that.pasteMultiSelect(e, true, target, clipboard);
                                });
                            } else {
                                that.pasteMultiSelect(e, true, target, clipboard);
                            }
                        });
                    } else {
                        this.$toast.error(this.translate("DRIVE.OFFLINE"), {timeout:false});
                        this.showSpinner = false;
                    }
                } else {
                    let sizeFuture = peergos.shared.util.Futures.incomplete();
                    this.reduceSizeCalculation(from, clipboard.path, clipboard.fileTreeNodes, 0, sizeFuture);
                    sizeFuture.thenApply(res => {
                        if (res) {
                            let copyFuture = peergos.shared.util.Futures.incomplete();
                            that.reduceCopy(from, clipboard.fileTreeNodes, target, multiSelectParams, copyFuture);
                            copyFuture.thenApply(res2 => {
                                if (res2) {
                                    that.showSpinner = false;
                                    clipboard.op = null;
                                    that.selectedFiles = [];
                                } else {
                                    // the copy stopped at an item, and the error dialog says which
                                    clipboard.stoppedIn = target.toLink();
                                    clipboard.stoppedAt = progress.done;
                                    that.$toast.dismiss(name);
                                }
                            });
                        } else {
                            // refused before anything was copied, and the refusal says why
                            that.$toast.dismiss(name);
                        }
                    });
                }
            }
		},
		paste(e, retrying, pasteTarget, pasted) {
			// pasteTarget and pasted are what a paste began with, for after a wait: by then the drive can be
			// elsewhere, and something else have been cut
			if (pasteTarget == null && this.archive != null) {
				this.pasteIntoArchive();
				return;
			}
			if (pasteTarget == null && this.selectedFiles.length > 1)
				return;
			var target = pasteTarget || (this.selectedFiles.length == 1 ? this.selectedFiles[0] : this.currentDir);
			var that = this;
			this.closeMenu();
			if (target.isDirectory()) {
				let clipboard = pasted || this.clipboard;
				if (typeof (clipboard) == undefined || clipboard.op == null || this.refusedOffline())
					return;

				if (clipboard.archiveCopy != null) {
					this.pasteFromArchive(target, clipboard);
					return;
				}
				// a cut or copy made while the folder was loading holds a stand-in, and the paste
				// needs the file itself, as a delete does; so does a paste onto a folder still loading
				let standIn = target.isWrapper ? target : clipboard.fileTreeNode;
				if (standIn.isWrapper) {
					that.showSpinner = true;
					standIn.getFile().thenApply(file => {
						that.showSpinner = false;
						if (standIn !== target)
							clipboard.fileTreeNode = file;
						that.paste(e, retrying, standIn === target ? file : target, clipboard);
					}).exceptionally(t => {
						that.showSpinner = false;
						return that.standInFailed(standIn.getName(), t);
					});
					return;
				}

				if (clipboard.fileTreeNode.samePointer(target)) {
					return;
				}
				that.showSpinner = true;


				if (clipboard.op == "cut") {
					let name = clipboard.fileTreeNode.getFileProperties().name;
					console.log("paste-cut " + name + " -> " + target.getFileProperties().name);
					let filePath = peergos.client.PathUtils.toPath(clipboard.path.split("/").filter(x => x.length > 0), name);
                                        target.getLatest(this.context.network).thenCompose(updatedTarget =>
                                            clipboard.parent.getLatest(that.context.network).thenCompose(updatedParent =>
                                            clipboard.fileTreeNode.getLatest(that.context.network)
                                            .thenCompose(updatedFile => updatedFile.moveTo(updatedTarget, updatedParent, filePath, that.context, callbacks.supplier(() => that.confirmMove()))
						.thenApply(function () {
							that.currentDirChanged();
							that.onUpdateCompletion.push(function () {
								that.showSpinner = false;
							});
						})))).exceptionally(function (throwable) {
							that.errorTitle = that.translate("DRIVE.MOVE.ERROR").replace("$NAME", name);
							that.errorBody = throwable.getMessage() || that.failureText(throwable);
							that.showError = true;
							that.showSpinner = false;
						});
                        clipboard.op = null;
				} else if (clipboard.op == "copy") {
					console.log("paste-copy");
                    if (this.quotaBytes.toString() == '0') {
                        if (retrying == null) {
                            this.updateQuota(quotaBytes => {
                                if (quotaBytes != null) {
                                    that.updateUsage(usageBytes => {
                                        that.paste(e, true, target, clipboard);
                                    });
                                } else {
                                    that.paste(e, true, target, clipboard);
                                }
                            });
                        } else {
                            this.$toast.error(this.translate("DRIVE.OFFLINE"), {timeout:false});
                            this.showSpinner = false;
                        }
                    } else {
                        this.calculateTotalSize(clipboard.fileTreeNode, clipboard.path).thenApply(statistics => {
                            if (Number(that.quotaBytes.toString()) < statistics.apparentSize) {
                                let errMsg = that.translate("DRIVE.COPY.TOTAL.SPACE.ERROR");
                                that.$toast.error(errMsg, {timeout:false, id: 'upload'})
                                that.showSpinner = false;
                            } else {
                                let spaceAfterOperation = that.checkAvailableSpace(statistics.apparentSize);
                                if (spaceAfterOperation < 0) {
                                    let errMsg = that.translate("DRIVE.COPY.SPACE.ERROR")
                                        .replace("$SPACE", helpers.convertBytesToHumanReadable('' + -spaceAfterOperation));
                                    that.$toast.error(errMsg, {timeout:false, id: 'upload'})
                                    that.showSpinner = false;
                                    return;
                                }
                                clipboard.fileTreeNode.copyTo(target, that.context)
                                    .thenApply(function () {
                                        that.currentDirChanged();
                                        that.onUpdateCompletion.push(function () {
                                            that.updateUsage();
                                            that.showSpinner = false;
                                        });
                                    }).exceptionally(function (throwable) {
                                        that.errorTitle = that.translate("DRIVE.COPY.ERROR").replace("$NAME", clipboard.fileTreeNode.getName());
                                        that.errorBody = throwable.getMessage() || that.failureText(throwable);
                                        that.showError = true;
                                        that.showSpinner = false;
                                    });
                            }
                        }).exceptionally(throwable => {
                            // the space it needs couldn't be counted, so nothing was copied
                            that.showSpinner = false;
                            that.$toast.error(that.failureText(throwable), {timeout:false, id: 'upload'});
                            return null;
                        });
                        clipboard.op = null;
                    }
				}
			}
		},
		calculateDirectorySize(file, path, accumulator, future) {
			let that = this;
			file.getChildren(this.context.crypto.hasher, this.context.network).thenApply(function (children) {
				let arr = children.toArray();
				for (var i = 0; i < arr.length; i++) {
					let child = arr[i];
					let childProps = child.getFileProperties();
					if (childProps.isDirectory) {
						accumulator.size += 4096;
						let newPath = path + "/" + childProps.name;
						accumulator.directoryMap.set(newPath, '');
						that.calculateDirectorySize(child, newPath, accumulator, future);
					} else {
						let size = that.getFileSize(childProps);
						accumulator.size += (size + (4096 - (size % 4096)));
					}
				}
				accumulator.directoryMap.remove(path);
				if (accumulator.directoryMap.size == 0) {
					future.complete(accumulator.size);
				}
			});
		},
		checkAvailableSpace(fileSize) {
		    if (this.currentDir != null && this.currentDir.getOwnerName() != this.context.username) {
		        if (this.sharedFolderFree == null)
		            return 0;
		        return this.sharedFolderFree - fileSize;
		    }
			return Number(this.quotaBytes.toString()) - (Number(this.usageBytes.toString()) + fileSize);
		},
		addToLauncher() {
            if (this.selectedFiles.length != 1)
                return false;
            let file = this.selectedFiles[0];
            this.closeMenu();

            let postFix = file.isDirectory() ? '/' : '';
            let link = this.path.join('/') + '/' + file.getName() + postFix;
            this.refreshAndAddShortcutLink(link, new Date(file.getFileProperties().created.toString() + "+00:00"));
		},
		refreshAndAddShortcutLink(link, created) {
		    let that = this;
            this.showSpinner = true;
            // Each step is a future of its own, and a failure inside one is not one the
            // chain around it sees: without a handler on each, a shortcut that could not
            // be read or written left the view under a spinner with nothing said.
            let failed = function (throwable) {
                that.showSpinner = false;
                that.$toast.error(that.cleanError(that.errText(throwable)));
                return null;
            };
            peergos.shared.user.App.init(this.context, "launcher").thenApply(launcherApp => {
                that.loadShortcutsFile(launcherApp).thenApply(shortcutsMap => {
                    if (shortcutsMap.get(link) == null) {
                        let entry = {added: new Date(), created: created};
                        shortcutsMap.set(link, entry)
                        that.updateShortcutsFile(launcherApp, shortcutsMap).thenApply(res => {
                            that.showSpinner = false;
                            that.$store.commit("SET_SHORTCUTS", shortcutsMap);
                        }).exceptionally(failed);
                    } else {
                        that.showSpinner = false;
                    }
                }).exceptionally(failed);
            }).exceptionally(failed);
		},
		showShareWith() {
			if (this.selectedFiles.length == 0)
				return;
			if (this.selectedFiles.length != 1)
				return;
			this.closeMenu();
			var file = this.selectedFiles[0];
			var filename = file.getFileProperties().name;
			let latestFile = this.files.filter(f => f.getName() == filename)[0];
			// a listing entry can still be the quick stand-in buildCapWrapper makes, which only has
			// the file's own methods (getOwnerName among them) once its getFile() has landed
			let that = this;
			let path = this.path;
			let ready = latestFile.isWrapper ? latestFile.getFile() : peergos.shared.util.Futures.of(latestFile);
			// a folder's sharing is read after its listing, so Share pressed as soon as the folder
			// shows can come before it is in
			let sharing = this.sharedWithState != null ? peergos.shared.util.Futures.of(this.sharedWithState)
				: this.context.getDirectorySharingState(peergos.client.PathUtils.directoryToPath(path.length == 0 ? ["/"] : path));
			ready.thenCompose(latest => sharing.thenApply(sharedWithState => {
				that.filesToShare = [latest];
				that.pathToFile = path;
				let fileSharedWithState = sharedWithState.get(filename);
				let read_usernames = fileSharedWithState.readAccess.toArray([]);
				let edit_usernames = fileSharedWithState.writeAccess.toArray([]);
				that.sharedWithData = { read_shared_with_users: read_usernames, edit_shared_with_users: edit_usernames };
				that.fromApp = false;
				that.displayName = latest.getFileProperties().name;
				that.allowReadWriteSharing = true;
				that.allowCreateSecretLink = true;
				that.showShare = true;
			})).exceptionally(t => that.standInFailed(filename, t));
		},
		closeShare() {
			this.showShare = false;
		},
		createSecretLinkMultiSelect() {
			if (this.selectedFiles.length == 0)
				return;
			if (this.selectedFiles.length > 100) {
				this.$toast.error(this.translate("DRIVE.LINK.MEMBER.TOO.MANY"));
				return;
			}
			let dirPath = peergos.client.PathUtils.directoryToPath(this.path);
			let paths = this.selectedFiles.map(f => peergos.client.PathUtils.toPath(this.path, f.getFileProperties().name).toString());
			let first = this.selectedFiles[0].getFileProperties();
			this.secretLinkMultiSelect = {
				paths: paths,
				path: dirPath.toString(),
				filename: first.name,
				name: paths.length == 1 ? first.name : paths.length + " " + this.translate("DRIVE.SHARE.LINK.ITEMS"),
				isFile: paths.length == 1 && !first.isDirectory,
				shareFolderWithFile: false,
				autoOpen: false,
			};
			let that = this;
			this.context.getLinkHost().thenApply(host => {
				that.secretLinkHost = host;
				that.showSecretLinkMultiSelect = true;
			});
		},
		closeSecretLinkMultiSelect() {
			this.showSecretLinkMultiSelect = false;
			this.secretLinkMultiSelect = null;
			this.forceSharedRefreshWithUpdate++;
			this.forceUpdate++;
		},

		updateContext(newContext) {
			// this.context = newContext;
			this.$store.commit('SET_CONTEXT', newContext);

		},

		changePath(path) {
			if (path == "/" && this.path.length == 0) {
				return; //already root
			}
			console.log('Changing to path:' + path);
			// the selection belongs to the folder it was made in. The listing clears it
			// when it arrives, which is a round trip later: until then the count of the
			// folder just left stands over the folder just entered
			this.selectedFiles = [];
			if (path.startsWith("/"))
				path = path.substring(1);

			// this.path = path ? path.split('/') : [];
			// without empty names, as every other setter of the path: one given with a trailing
			// slash left an empty last name, and the rows listed for it looked their files up
			// under a path with an extra slash, which finds nothing
		        let pathArr = path.split('/').filter(n => n.length > 0)
                        this.$store.commit('SET_PATH', pathArr)

			this.showSpinner = true;
			this.updateHistory("Drive", path, {filename:""});
		},
        reduceDownload(index, files, future) {
            let that = this;
            if (index == files.length) {
                future.complete(true);
            } else {
                let file = files[index];
                if (file.isWrapper)
                   file.getFile().thenApply(fullfile => {
                       that.downloadFile(fullfile).thenApply(res => {
                        setTimeout(() => that.reduceDownload(index + 1, files, future), 10);//browser download may fail on tiny files if timeout not used
                    });
                   }).exceptionally(t => {
                       // say which, and go on with the rest
                       that.standInFailed(file.getName(), t);
                       setTimeout(() => that.reduceDownload(index + 1, files, future), 10);
                       return null;
                   });
                else
                    that.downloadFile(file).thenApply(res => {
                        setTimeout(() => that.reduceDownload(index + 1, files, future), 10);//browser download may fail on tiny files if timeout not used
                    });
            }
        },
        createThumbnailMultiSelect() {
            if (this.currentDir == null)
                return false;
            if (this.selectedFiles.length == 0)
                return;
            let mediaFiles = [];
            for (var i = 0; i < this.selectedFiles.length; i++) {
                let file = this.selectedFiles[i];
                if (!file.isDirectory()) {
                    if (file.props.thumbnail.ref == null) {
                            var mimeType = file.props.mimeType;
                            if (mimeType.startsWith("video") && this.isStreamingAvailable) {
                                mediaFiles.push(file);
                            } else if(mimeType.startsWith("image") || mimeType.startsWith("audio/mpeg")) {
                                mediaFiles.push(file);
                            }
                    }
                }
            }
            this.reduceCreateThumbnail(mediaFiles, 0);
        },
        reduceCreateThumbnail(files, index) {
            let that = this;
            if (index == files.length) {
                this.currentDirChanged();
            } else {
                let file = files[index];
                file.calculateAndUpdateThumbnail(this.context.network, this.context.crypto).thenApply(res => {
                    that.reduceCreateThumbnail(files, index + 1);
                }).exceptionally(function(throwable) {
                    that.reduceCreateThumbnail(files, index + 1);
                });
            }
        },
        downloadAllMultiSelect() {
            if (this.currentDir == null)
                return false;
            if (this.selectedFiles.length == 0)
                return;
            if (!this.isStreamingAvailable) {
                this.showToastError(this.translate("DRIVE.DOWNLOAD.MULTIPLE.STREAM.ERROR"));
                return;
            }
            let foundFolder = false;
            for (var i = 0; i < this.selectedFiles.length; i++) {
                let file = this.selectedFiles[i];
                if (file.isDirectory()) {
                    foundFolder = true;
                }
            }
            let that = this;
            if (foundFolder) {
                that.zipAndDownloadMultiSelect();
            } else {
                let files = this.selectedFiles.slice();
                let future = peergos.shared.util.Futures.incomplete();
                this.reduceDownload(0,files, future);
                future.thenApply(res => {
                    that.selectedFiles = [];
                });
            }
        },
		// a file's menu acts on what is selected: so do the gallery's buttons, on the file it shows
		withFile(file, action) {
			this.selectedFiles = [file];
			action();
		},
		downloadAll() {
			if (this.selectedFiles.length == 0)
				return;
			this.closeMenu();
			for (var i = 0; i < this.selectedFiles.length; i++) {
				var file = this.selectedFiles[i];
				this.navigateOrDownload(file);
			}
		},

                viewFile() {
                    this.openFile(false)
                },

		editFile() {
                    this.openFile(true)
                },

        // Picks up an open that had to wait - for the apps, or for a listed file to be read. A listing
        // arriving meanwhile empties the selection, which isn't the user changing their mind: going
        // elsewhere, or picking something else, is.
        resumeOpen(filename, path, writable, waited) {
            let unchanged = this.selectedFiles.length == 0
                || (this.selectedFiles.length == 1 && this.selectedFiles[0].getName() == filename);
            let current = this.files.find(f => f.getName() == filename);
            if (this.closed || this.getPath != path || this.picking || ! unchanged || current == null)
                return;
            this.selectedFiles = [current];
            this.openFile(writable, waited);
        },

		openFile(writable, waited = 0) {
		    // TODO: once we support selecting files re-enable this
		    //if (this.selectedFiles.length == 0)
		    //    return;
		    this.closeMenu();
		    if (this.selectedFiles.length == 0)
			    return;
            let that = this;
		    var file = this.selectedFiles[0];
		    var filename = file.getName();
            // Which app opens a file depends on the apps installed, read once after sign-in. A file
            // opened before they are in would skip them - its default app, and the choice between
            // two that open it - for an inbuilt viewer, so it waits for them, ten seconds at most.
            // A secret link reads no apps, so has none to wait for.
            if (this.context.username != null && ! this.sandboxedApps.appsLoaded && waited < 100) {
                let path = this.getPath;
                setTimeout(() => that.resumeOpen(filename, path, writable, waited + 1), 100);
                return;
            }

		    if (file.isArchiveEntry) {
		        let archiveApp = this.archiveViewer(file);
		        if (archiveApp == null) { // nothing can show it, so hand it over
		            this.confirmDownload(file, () => that.downloadFile(file));
		            return;
		        }
		        this.appArgs = {filename: filename};
		        this.openFileOrDir(archiveApp, this.getPath, this.appArgs, false);
		        return;
		    }

            if (file.isWrapper) {
                let path = this.getPath;
                return file.getFile().thenApply(f => that.resumeOpen(filename, path, writable, waited))
                    .exceptionally(t => that.standInFailed(filename, t));
            }

            var app = this.getApp(file, this.getPath, writable);
            if (app != "hex" && app != "editor") {
                var args = {filename:filename}
                this.appArgs = args;
                this.openFileOrDir(app, this.getPath, args, writable);
            } else { //get from recommended apps if possible
                let recommendedApp = this.getRecommendedViewer(file);
                if (this.context.username == null && recommendedApp != null) {
                    this.readAppProperties(recommendedApp, "/peergos/recommended-apps/").thenApply(props => {
                        if (props == null) {
                            var args = {filename:filename}
                            that.appArgs = args;
                            that.openFileOrDir(app, that.getPath, args, writable);
                        } else {
                            that.sandboxAppName = recommendedApp;
                            that.currentFile= file;
                            that.currentPath= that.getPath;
                            that.appSandboxProps = props;
                            that.showAppSandbox = true;
                        }
                    });
                } else {
                    let userApps = this.availableAppsForFile(file);
                    var args = {filename:filename}
                    this.appArgs = args;
                    let options = userApps.concat(this.getInbuiltApps(file));
                    let defaultApp = this.getDefaultApp(file);
                    if (userApps.length > 0 && options.some(a => a.name == defaultApp)) {
                        this.openFileOrDir(defaultApp, this.getPath, args, writable);
                    } else if (userApps.length > 1) {
                        this.chooseApp(file, options, writable);
                    } else if (userApps.length == 1 && app != "editor") {
                        this.openFileOrDir(userApps[0].name, this.getPath, args, writable);
                    } else {
                        if (recommendedApp != null) {
                            this.navigateToRecommendedApps(recommendedApp);
                        } else {
                            this.openFileOrDir(app, this.getPath, args, writable);
                        }
                    }
                }
            }
		},
        // keyed by extension, as that is mostly what apps register for
        defaultAppKey(file) {
            let name = file.getName();
            let dot = name.lastIndexOf(".");
            return dot > 0 ? "." + name.substring(dot + 1).toLowerCase() : file.getFileProperties().mimeType;
        },
        getDefaultApp(file) {
            try {
                let prefs = JSON.parse(localStorage.getItem("defaultApps") || "{}");
                return prefs[this.defaultAppKey(file)] || null;
            } catch (e) {
                return null;
            }
        },
        setDefaultApp(file, appName) {
            try {
                let prefs = JSON.parse(localStorage.getItem("defaultApps") || "{}");
                prefs[this.defaultAppKey(file)] = appName;
                localStorage.setItem("defaultApps", JSON.stringify(prefs));
            } catch (e) {}
        },
        chooseApp(file, options, writable) {
            let that = this;
            let path = this.getPath;
            this.appChoiceFilename = file.getName();
            this.appChoiceOptions = options;
            this.appChoiceConsumer = (index, remember) => {
                let app = options[index].name;
                if (remember)
                    that.setDefaultApp(file, app);
                let args = {filename: file.getName()};
                that.appArgs = args;
                that.openFileOrDir(app, path, args, writable);
            };
            this.showAppChoice = true;
        },
        navigateToRecommendedApps: function(appName) {
            let that = this;
            let path = "/peergos/recommended-apps/";
            this.context.getByPath(path + "index.html").thenApply(function(fileOpt){
                if (fileOpt.ref != null && fileOpt.get().getFileProperties().sizeLow() > 20) {
                    that.$toast(that.translate("DRIVE.INSTALL_DEDICATED_APP"), {timeout:false});
                    that.showAppSandbox = true;
                    that.sandboxAppName = '$$app-gallery$$';
                    that.currentFile = fileOpt.get();
                    that.currentPath = path;
                    that.htmlAnchor = appName;
                } else {
                    let file = that.selectedFiles[0];
                    let filename = file.getName();
                    let writable = file.isWritable();
                    let args = {filename:filename}
                    that.appArgs = args;
                    let app = that.getApp(file, that.getPath, writable);
                    that.openFileOrDir(app, that.getPath, args, writable);
                }
            });
        },
		navigateOrDownload(file) {
			if (this.showSpinner) // disable user input whilst refreshing
				return;
			if (file.isDirectory()) {
				this.navigateToSubdir(file.getFileProperties().name);
			} else {
				var that = this;
				this.confirmDownload(file, () => {
                                    if (file.isWrapper)
                                        file.getFile().thenApply(fullfile => {that.downloadFile(fullfile);})
                                            .exceptionally(t => that.standInFailed(file.getName(), t));
                                    else
                                        that.downloadFile(file);
                                });
			}
		},

		// While files are being picked a click adds to the pick rather than opening, on either
		// platform - the whole tile, or a name in the list, so no part of it means something else.
		// A phone gets into that state by pressing and holding; a desktop has the circle and the
		// menu's Select. With nothing being picked, a click opens - unless it closed a file's menu,
		// which the press it began with does, a bottom sheet on a phone with nothing else to tap.
		openOrSelect(file, event) {
			// Enter has no press, and opens while files are being picked too: Space is the key that picks
			let key = event != null && event.type == "keydown";
			if (this.menuAtPress && ! key)
				return;
			if (this.picking && ! key)
				return this.toggleSelection(file);
			this.picking = false;
			this.navigateDrive(file, event);
		},

		navigateDrive(file, event) {
			this.closeMenu();
            // console.log(file, 'navigateDrive' )
			// Enter opens at once, as a tap does: a key has no double press
			let touch = this.isTouch(event) || (event != null && event.type == "keydown");
			// a quick second tap - which UI Events counts as detail 2, where the browser counts taps -
			// is one open, not two
			if (touch && event != null && event.detail > 1)
				return;
			if (file.isDirectory() || this.isArchiveFile(file.getFileProperties())) {
				// a zip is browsed into, like a directory, rather than opened
				this.navigateToSubdir(file.getFileProperties().name);
			} else if (touch) {
				// A finger opens a file with one tap, as the file apps on phones and tablets do, and
				// as it opens a folder: press and hold is what picks.
				this.selectedFiles = [file];
				this.openFile();
			} else {
			    let newClickedFilename = file.getFileProperties().name;
			    let existingClickedFilename = this.clickedFilename;
			    this.clickedFilename = newClickedFilename;
                this.clicks++;
                if (this.clicks === 1) {
                    this.clickTimer = setTimeout( () => { this.clicks = 0}, this.dblClickDelay);
                } else {
                    clearTimeout(this.clickTimer);
                    if (newClickedFilename == existingClickedFilename) {
                        this.selectedFiles = [file];
                        this.openFile();
                    }
                    this.clicks = 0;
                }
			}
			if (touch)
				this.ignoreSecondClick();
		},
		// The second click of a double click or tap lands on whatever the first one opened in its
		// place - a viewer's controls, the rows of the choice of app or the mask that closes it - and
		// is not meant for it. That is the drive's own views: a click inside an app's or a viewer's
		// frame is the frame's, and never reaches this window.
		ignoreSecondClick() {
			window.addEventListener("click", e => {
				if (e.detail > 1) {
					e.stopPropagation();
					e.preventDefault();
				}
			}, {capture: true, once: true});
		},
		// Whether a click came from a finger, or a pen, which taps as a finger does: the click says so
		// itself where the browser makes it a PointerEvent, and otherwise the screen's main pointer does.
		isTouch(event) {
			if (event != null && event.pointerType)
				return event.pointerType != "mouse";
			return window.matchMedia != null && window.matchMedia("(pointer: coarse)").matches;
		},
		navigateToSubdir(name) {
			this.changePath(this.getPath + name);
		},
		getFileClass(file) {
			if (file.isDirectory())
				return "dir";
			return "file"
		},
        dragStart: function(ev, treeNode) {
            console.log("dragstart");

            ev.dataTransfer.effectAllowed='move';
            var id = ev.target.id;
            ev.dataTransfer.setData("text/plain", id);
            var owner = treeNode.getOwnerName();
            var me = this.context.username;
            if (owner === me) {
                this.dragged = {
                    parent: this.currentDir,
                    fileTreeNode: treeNode,
                    op: "cut"
                };
            } else {
                ev.dataTransfer.effectAllowed='copy';
                this.dragged = {
                    fileTreeNode: treeNode,
                    op: "copy"
                };
            }
            // not in a secret link: a copy of several counts the space first, which is never told there
            if (this.isMarked(treeNode) && this.selectedFiles.length > 1 && ! this.isSecretLink) {
                Object.assign(this.dragged, {fileTreeNodes: this.selectedFiles.slice(), path: this.getPath});
                // the count is what is seen to move
                ev.dataTransfer.setDragImage(this.$refs.selectionBar.$el.querySelector('.app-dropdown'), 0, 0);
            }
            // over when it ends, dropped or not; a drop has taken what it needs by then
            ev.target.addEventListener('dragend', () => { this.dragged = null; }, {once: true});
        },
        // DragEvent, FileTreeNode => boolean
        drop: function(ev, target) {
            console.log("drop");
            ev.preventDefault();
            // the drop zone around the cards handles this event too as it bubbles,
            // and would upload a second copy, into the folder being looked at
            // rather than the one aimed at
            ev.stopPropagation();
            // files dragged in from outside land here when aimed at a card rather
            // than at empty space: upload them, into this folder if it is one
            if (ev.dataTransfer.files != null && ev.dataTransfer.files.length > 0) {
                this.dndDrop(ev, target.isDirectory() ? target.getFileProperties().name : null);
                return;
            }
            var moveId = ev.dataTransfer.getData("text");
            var id = ev.currentTarget.id;
            var that = this;
            if(id != moveId && target.isDirectory()) {
                const dragged = this.dragged;
                // one's own home, in the folder with the homes, stays there
                if (dragged == null || (this.path.length == 0 && dragged.op == "cut"))
                    return;
                // taken now: a source the move re-renders may never see its dragend
                this.dragged = null;
                if (dragged.fileTreeNodes != null) {
                    if (! dragged.fileTreeNodes.includes(target))
                        this.pasteMultiSelect(ev, null, target, dragged);
                    return;
                }
                that.showSpinner = true;
                let folder = target.isWrapper ? target.getFile() : peergos.shared.util.Futures.of(target);
                if (dragged.op == "cut") {
        		    var name = dragged.fileTreeNode.getFileProperties().name;
                    console.log("drop-cut " + name + " -> "+target.getFileProperties().name);
                    let filePath = peergos.client.PathUtils.toPath(that.path, name);
                    folder.thenCompose(into => dragged.fileTreeNode.moveTo(into, dragged.parent, filePath, this.context, callbacks.supplier(() => that.confirmMove())))
                    .thenApply(function() {
                        that.currentDirChanged();
			            that.onUpdateCompletion.push(function() {
                            that.showSpinner = false;
			            });
                    }).exceptionally(function(throwable) {
                        that.errorTitle = that.translate("DRIVE.MOVE.ERROR")
                            .replace("$NAME", dragged.fileTreeNode.getName());
                        that.errorBody = throwable.getMessage() || that.failureText(throwable);
                        that.showError = true;
                        that.showSpinner = false;
                    });
                } else if (dragged.op == "copy") {
                    console.log("drop-copy");
                    var file = dragged.fileTreeNode;
                    var props = file.getFileProperties();
                    folder.thenCompose(into => file.copyTo(into, this.context))
                    .thenApply(function() {
                        that.currentDirChanged();
                        that.onUpdateCompletion.push(function() {
                            that.showSpinner = false;
                        });
                    }).exceptionally(function(throwable) {
                        that.errorTitle = that.translate("DRIVE.COPY.ERROR")
                            .replace("$NAME", dragged.fileTreeNode.getName());
                        that.errorBody = throwable.getMessage() || that.failureText(throwable);
                        that.showError = true;
                        that.showSpinner = false;
                    });
                }
            }
        },
		isProfileViewable: function() {
           try {
               if (this.currentDir.props.name != "/")
                   return false;
               if (this.selectedFiles.length != 1)
                   return false;
               return this.selectedFiles[0].isDirectory()
           } catch (err) {
               return false;
           }
        },

        isPasteToFolderMultiSelectAvailable(target) {
            if (this.currentDir == null)
                return false;

            if (typeof (this.clipboardMultiSelect) == undefined || this.clipboardMultiSelect == null ||
                this.clipboardMultiSelect.op == null || typeof (this.clipboardMultiSelect.op) == "undefined")
                return false;
            if (target == null)
                return false;
            return target.isWritable() && target.isDirectory();
        },

		openMenu(file) {
			// console.log(file)
			if (this.isPasteToFolderMultiSelectAvailable(file)) {
                this.multiSelectTargetFolder = file;
                this.viewPasteMenu = true
                Vue.nextTick(() => {
                    this.$refs.drivePasteMenu.$el.focus()
                });
			} else {
			    this.multiSelectTargetFolder = null;
			    this.picking = false;
                if (file) {
                    this.selectedFiles = [file];
                } else {
                    this.selectedFiles = [this.currentDir];
                }

                this.viewMenu = true
                this.checkOfflinePinned();
                Vue.nextTick(() => {
                    this.$refs.driveMenu.$el.focus()
                });
            }
		},

		createNewApp() {
			if (this.refusedOffline())
				return;
            this.prompt_new_app_func = function (appName, permissions) {
                this.buildNewAppSkeleton(appName, permissions);
            }.bind(this);
            this.showNewAppPrompt = true;
		},

        buildNewAppSkeleton(appDisplayName, permissions) {
			var that = this;
            let appNameLowercase = appDisplayName.toLowerCase();
            let dupApp = this.sandboxedApps.appsInstalled.slice().filter(app => app.displayName.toLowerCase() == appNameLowercase);
            if (dupApp.length != 0) {
                this.$toast.error(this.translate("DRIVE.APP.EXISTS").replace("$NAME", appDisplayName));
                return;
            }
            let launchable = permissions.filter(p => p == 'EDIT_CHOSEN_FILE' || p == 'READ_CHOSEN_FOLDER').length == 0 ? true : false;
            let folderAction = permissions.filter(p => p == 'READ_CHOSEN_FOLDER').length == 0 ? false : true;
			this.showSpinner = true;
			let appName = appDisplayName.replaceAll(' ', '').toLowerCase().trim();
            let encoder = new TextEncoder();
            let props = {"schemaVersion": "1", "displayName": appDisplayName, "name": appName,
                "version": "0.0.1", "author": this.context.username, "folderAction": folderAction,
                "description": "", "launchable": launchable,
                "fileExtensions": [], "mimeTypes": [], "fileTypes": [], "permissions": permissions
            };
            let manifestUint8Array = encoder.encode(JSON.stringify(props, null, 2));
            let appManifest = convertToByteArray(manifestUint8Array);
            let manifestReader = new peergos.shared.user.fs.AsyncReader.ArrayBacked(appManifest);
            let manifestProps =
                    new peergos.shared.user.fs.FileWrapper.FileUploadProperties("peergos-app.json", callbacks.supplier(() => manifestReader), 0,
                        manifestUint8Array.byteLength, java.util.Optional.empty(), java.util.Optional.empty(), false, true, x => {});
            let html = '<!DOCTYPE html>\n' +
            '<html lang="en">\n' +
            '    <head>\n' +
            '        <meta charset="UTF-8">\n' +
            '        <meta name="viewport" content="width=device-width, initial-scale=1">\n' +
            '        <title>App: ' + appDisplayName + '</title>\n' +
            '    </head>\n' +
            '    <body>\n' +
            '	<h1>' + appDisplayName + '</h1>\n' +
            '    </body>\n' +
            '</html>';
            let indexUint8Array = encoder.encode(html);
            let appIndexPage = convertToByteArray(indexUint8Array);
            let indexReader = new peergos.shared.user.fs.AsyncReader.ArrayBacked(appIndexPage);
            let indexPageProps =
                    new peergos.shared.user.fs.FileWrapper.FileUploadProperties("index.html", callbacks.supplier(() => indexReader), 0,
                        indexUint8Array.byteLength, java.util.Optional.empty(), java.util.Optional.empty(), false, true, x => {});
            let folderUPList = [];
            let appFolderProps = new peergos.shared.user.fs.FileWrapper.FolderUploadProperties(
                peergos.client.JsUtil.asList([appName]), peergos.client.JsUtil.asList([manifestProps]));
            folderUPList.push(appFolderProps);
            let assetFolderProps = new peergos.shared.user.fs.FileWrapper.FolderUploadProperties(
                peergos.client.JsUtil.asList([appName, 'assets']), peergos.client.JsUtil.asList([indexPageProps]));
            folderUPList.push(assetFolderProps);

            let folderStream = peergos.client.JsUtil.asList(folderUPList).stream();
            let alwaysResumeFileUpload = function(f) {
                let future = peergos.shared.util.Futures.incomplete();
                future.complete(true);
                return future;
            }
            var commitWatcher = callbacks.supplier(function() {
                return true;
            });
            this.currentDir.uploadSubtree(folderStream, this.getMirrorBatId(this.currentDir), this.context.network,
                this.context.crypto, this.context.getTransactionService(),
                f => alwaysResumeFileUpload(f),
                f => peergos.shared.util.Futures.of(true),
                commitWatcher, transfers.never).thenApply(res => {
                    that.showSpinner = false;
                    that.updateCurrentDir();
                    that.updateUsage();
            }).exceptionally(function (throwable) {
                that.errorTitle = that.translate("DRIVE.APP.ERROR");
                that.errorBody = throwable.getMessage();
                that.showError = true;
                that.showSpinner = false;
            });
        },

		createBlankFile() {
			if (this.refusedOffline())
				return;
		    let that = this;
			this.prompt_placeholder = this.translate("DRIVE.FILENAME.PLACEHOLDER");
			this.prompt_message = this.translate("DRIVE.FILENAME");
			this.prompt_value = '';
			this.prompt_action = this.translate("PROMPT.OK");
			this.prompt_consumer_func = function (prompt_result) {
				if (prompt_result === null)
					return;
				let fileName = prompt_result.trim();
				if (fileName === '')
					return;
                if (fileName.includes("/"))
                    return
				if (that.disallowedFilenames.get(fileName) != null) {
				    that.showToastError(that.translate("DRIVE.FILENAME.INVALID"));
				    return;
                }
    			let fileData = peergos.shared.user.JavaScriptPoster.emptyArray();
				this.uploadEmptyFile(fileName, fileData);
			}.bind(this);
			this.showPrompt = true;
		},

		createBlankImageFile() {
			if (this.refusedOffline())
				return;
			this.prompt_consumer_func = function (prompt_result) {
				if (prompt_result === null)
					return;
				let fileName = prompt_result.trim();
				if (fileName === '')
					return;
    			let fileData = this.createBlankImage(fileName);
				this.uploadEmptyFile(fileName, fileData);
			}.bind(this);
			this.showNewImageFilePrompt = true;
		},

		uploadEmptyFile(filename, fileData) {
			this.showSpinner = true;
			let that = this, from = this.getPath;
			// let context = this.getContext();
			let reader = new peergos.shared.user.fs.AsyncReader.ArrayBacked(fileData);
			this.currentDir.uploadFileJS(filename, reader, 0, fileData.length,
				false, that.getMirrorBatId(that.currentDir), this.context.network, this.context.crypto, function (len) { },
				this.context.getTransactionService(),
				f => peergos.shared.util.Futures.of(false),
				transfers.never
			).thenApply(function (res) {
				if (that.movedOnFrom(from))
					return;
				that.currentDir = res;
				that.updateFiles();
				that.onUpdateCompletion.push(function () {
					that.showSpinner = false;
				});
			}).exceptionally(function (throwable) {
				that.showSpinner = false;
				that.errorTitle = that.translate("DRIVE.CREATE.ERROR");
				that.errorBody = throwable.getMessage();
				that.showError = true;
			})
		},
 		createBlankImage(filename) {
        	var imageFormat = null;
        	let dotIndex = filename.indexOf('.');
            let fileExtension = filename.substring(filename.lastIndexOf('.') + 1);
            if (fileExtension == 'jpg') {
                imageFormat = "image/jpeg";
            } else if (fileExtension == 'png') {
                imageFormat = "image/png";
            }
            var canvas = document.createElement('canvas');
            canvas.width = 800;
            canvas.height = 600;
            let dataUrl = canvas.toDataURL(imageFormat);
            let prefix = "data:" + imageFormat + ";base64,";
            let binaryThumbnail = window.atob(dataUrl.substring(prefix.length));
            var data = new Int8Array(binaryThumbnail.length);
            for (var i = 0; i < binaryThumbnail.length; i++) {
                data[i] = binaryThumbnail.charCodeAt(i);
            }
            return convertToByteArray(data);
		},
		rename() {
			if (this.selectedFiles.length == 0 || this.refusedOffline())
				return;
			if (this.selectedFiles.length > 1)
				throw "Can't rename more than one file at once!";
			let file = this.selectedFiles[0];
			let fileProps = file.getFileProperties();
			let old_name = fileProps.name
			this.closeMenu();
			let fileType = fileProps.isDirectory ? "directory" : "file";

			this.prompt_placeholder = this.translate("DRIVE.RENAME.PLACEHOLDER");
			this.prompt_value = old_name;
			this.prompt_message = this.translate("DRIVE.RENAME.TITLE");
			var that = this;
			this.prompt_consumer_func = function (prompt_result) {
				if (prompt_result === null)
					return;
				if (prompt_result === old_name)
					return;
				let newName = prompt_result.trim();
				if (newName === '')
					return;
				if (newName === '.' || newName === '..')
					return;
				that.showSpinner = true;
				console.log("Renaming " + old_name + "to " + newName);
				if (file.isArchiveEntry) {
					that.renameInArchive(file, newName);
					return;
				}
				Vue.nextTick(function () {
					let filePath = peergos.client.PathUtils.toPath(that.path, old_name), from = that.getPath;
					file.rename(newName, that.currentDir, filePath, that.context)
						.thenApply(function (parent) {
							if (that.movedOnFrom(from))
								return;
							that.currentDir = parent;
							that.updateFiles();
							that.showSpinner = false;
						}).exceptionally(function (throwable) {
							if (! that.movedOnFrom(from))
								that.updateFiles();
						    that.errorTitle = that.translate("DRIVE.RENAME.ERROR")
                                                        .replace("$TYPE", fileType)
                                                        .replace("$NAME", old_name);
							that.errorBody = throwable.getMessage();
							that.showError = true;
							that.showSpinner = false;
						});
				});
			};
			this.prompt_action = this.translate("PROMPT.OK");
			this.showPrompt = true;
		},

		deleteFilesMultiSelect() {
			var selectedCount = this.selectedFiles.length;
			if (selectedCount == 0 || this.refusedOffline())
				return;
            var that = this;
            // what the question is about is what goes: a listing that arrives while it is up
            // clears the selection, and the answer would otherwise delete nothing
            let selected = this.selectedFiles.slice();
            this.confirmDeleteMultiSelect(selectedCount, (prompt_result) => {
                that.showPrompt = false;
                if (prompt_result != null) {
                    if (that.archive != null) {
                        that.selectedFiles = [];
                        that.deleteFromArchive(selected);
                        return;
                    }
                    that.showSpinner = true;
                    // the files are on their way out, so the count goes with them: left to
                    // the callbacks below it survives a usage call that never answers, and
                    // the bar then counts files that are no longer there
                    that.selectedFiles = [];
                    that.deleteSelection(selected);
                }
            });
		},

		// The listing hands out stand-ins that fill themselves in later, so a selection made
		// before that holds some; the delete needs the files themselves.
		deleteSelection(selected) {
		    let that = this;
		    let standIn = selected.find(f => f.isWrapper);
		    if (standIn != null) {
		        standIn.getFile().thenApply(file => that.deleteSelection(selected.map(f => f === standIn ? file : f)))
		            .exceptionally(t => that.deleteFailed(t, standIn.getName()));
		        return;
		    }
		    let parent = this.currentDir;
		    let filesToDelete = peergos.client.JsUtil.asList(selected);
		    let path = this.getPath;
		    let parentPath = peergos.client.PathUtils.directoryToPath(path.split('/').filter(n => n.length > 0));
		    peergos.shared.user.fs.FileWrapper.deleteChildren(parent, filesToDelete, parentPath, this.context).thenApply(updatedParent => {
		        that.updateUsage(usageBytes => {
		            that.updateCurrentDirectory(null , () => {
		                that.showSpinner = false;
		            });
		        });
		    }).exceptionally(t => that.deleteFailed(t));
		},

		// name: the row it failed on, when that's known
		deleteFailed(throwable, name) {
		    this.errorTitle = this.translate("DRIVE.DELETE.ERROR");
		    // A stand-in whose file has gone fails with no message, which the dialog showed as
		    // "Unknown error". The dialog decodes what it's given, so what doesn't come from the
		    // exception is encoded for it: a name may hold a % or a +.
		    let message = throwable.getMessage();
		    this.errorBody = message != null ? message :
			encodeURIComponent((name != null ? name + ": " : "") + this.failureText(throwable));
		    this.showError = true;
		    this.showSpinner = false;
		},

		confirmDeleteMultiSelect(fileCount, deleteFn) {
			this.prompt_placeholder = null;
		    this.prompt_message = this.translate("DRIVE.DELETE.CONFIRM")
                        .replace("$COUNT", fileCount);
			this.prompt_value = '';
			this.prompt_consumer_func = deleteFn;
			this.prompt_action = this.translate("PROMPT.OK");
			this.showPrompt = true;
		},

		trashFilesMultiSelect() {
			let selected = this.selectedFiles.slice();
			if (selected.length == 0 || this.refusedOffline())
				return;
			this.selectedFiles = [];
			this.trashSelection(selected);
		},

		trashFile() {
			if (this.selectedFiles.length == 0 || this.refusedOffline())
				return;
			this.closeMenu();
			let file = this.selectedFiles[0];
			this.selectedFiles = this.selectedFiles.filter(f => f !== file);
			this.trashSelection([file]);
		},

		// One move each, in turn: those done before a failure stay in the trash, and are counted as gone. The toast
		// offers to undo the move, as long as it shows.
		async trashSelection(selected) {
			this.showSpinner = true;
			let parent = this.currentDir;
			let folder = this.path.slice();
			let moved = [];
			try {
				for (const item of selected) {
					if (selected.length > 1)
						this.spinnerMessage = (moved.length + 1) + " / " + selected.length;
					let file = item.isWrapper ? await this.trashCall(item.getFile()) : item;
					moved.push(await this.moveToTrash(file, parent, folder));
				}
			} catch (t) {
				if (t.getMessage != null)
					this.deleteFailed(t);
				else // a JavaScript error, which deleteFailed can't read
					this.$toast.error(String(t), {timeout: false});
			}
			// not once Drive has gone, where its Undo would act out of sight
			if (moved.length > 0 && ! this.closed) {
				// one at a time: the latest move's replaces the last
				if (this.undoToast != null)
					this.$toast.dismiss(this.undoToast);
				// only its buttons act on it: a tap beside Undo, or a press that slides, doesn't throw it away
				this.undoToast = this.$toast({component: ToastAction, props: {
					text: moved.length == 1 ? this.translate("DRIVE.TRASHED.ONE") : this.translate("DRIVE.TRASHED").replace("$COUNT", moved.length),
					label: this.translate("DRIVE.TRASHED.UNDO"),
				}, listeners: {action: () => this.undoTrash(moved)}}, {timeout: 10000, closeOnClick: false, draggable: false});
			}
			this.spinnerMessage = '';
			this.updateCurrentDirectory(null, () => {
				this.showSpinner = false;
			});
			this.refreshTrashBytes();
		},

		// back where they were, as Restore puts them, for the toast's Undo, which says where they went
		async undoTrash(ids) {
			// the toasts are above the spinner, so Undo can be pressed while the Drive is still busy: it waits its turn
			while (this.showSpinner)
				await new Promise(done => { const stop = this.$watch('showSpinner', on => { if (! on) { stop(); done(); } }); });
			this.showSpinner = true;
			try {
				let paths = await this.restoreTrashed(ids);
				if (paths.length == 1)
					this.toastRestored(paths[0]);
				else if (paths.length > 1)
					this.$toast(this.translate("DRIVE.UNTRASHED").replace("$COUNT", paths.length));
			} catch (t) {
				this.trashFailed(t);
			}
			this.updateCurrentDirectory(null, () => {
				this.showSpinner = false;
			});
			this.refreshTrashBytes();
		},

		deleteFile() {
			var selectedCount = this.selectedFiles.length;
			if (selectedCount == 0 || this.refusedOffline())
				return;

			this.closeMenu();
            var file = this.selectedFiles[0];
            var that = this;
            var parent = this.currentDir;

            this.confirmDelete(file, (prompt_result) => {
                if (prompt_result != null) {
                    that.deleteOne(file, parent, this.context);
                }
            });
		},

		deleteOne(file, parent, context) {
			// whatever else stays selected, the one being deleted does not
			this.selectedFiles = this.selectedFiles.filter(f => f !== file);
			if (file.isArchiveEntry) {
				this.deleteFromArchive([file]);
				return;
			}
			if (file.isWrapper) {
				// a stand-in from a listing still filling in: the delete needs the file itself
				file.getFile().thenApply(real => this.deleteOne(real, parent, context))
					.exceptionally(t => this.standInFailed(file.getName(), t));
				return;
			}
			let name = file.getFileProperties().name;
			console.log("deleting: " + name);
			this.showSpinner = true;
			var that = this;
			let filePath = peergos.client.PathUtils.toPath(that.path, name);
			file.remove(parent, filePath, context)
				.thenApply(function (b) {
					that.currentDirChanged();
					that.showSpinner = false;
					that.updateUsage();
				}).exceptionally(function (throwable) {
					that.showSpinner = false;
					that.$toast.error(that.translate("DRIVE.DELETE.FILE.ERROR").replace("$NAME", file.getFileProperties().name).replace("$MESSAGE", throwable.getMessage()), {timeout:false, id: 'deleteFile'})
					that.updateUsage();
				});
		},


		// "" | "people" | "link" | "people link". Each of the two draws its own mark, and
		// isShared() counts people alone, so a file reachable only through a secret link has
		// to be asked for separately or it would carry no mark at all.
		shareKind(file) {
			if (this.currentDir == null || this.archive != null || this.sharedWithState == null)
				return "";
			let filename = file.getFileProperties().name;
			let kind = this.sharedWithState.isShared(filename) ? "people" : "";
			if (this.sharedWithState.hasLink(filename))
				kind = kind == "" ? "link" : "people link";
			return kind;
		},



		// clicking the empty space around the files clears the selection, as every
		// other file manager does. A row, a tile or any control inside one is not
		// empty space, and neither is a menu opened over it.
		clearSelectionOnEmptySpace(event) {
			// with one of these keys held it is a click that missed its file
			if (this.selectedFiles.length == 0 || this.boxDrawn || event.ctrlKey || event.metaKey || event.shiftKey || ! this.isEmptySpace(event.target))
				return;
			this.selectedFiles = [];
		},

		closePrompt() {
			this.showPrompt = false;
		},
		closeNewImageFilePrompt() {
			this.showNewImageFilePrompt = false;
		},
        closeNewAppPrompt() {
            this.showNewAppPrompt = false;
        },
		closeMenu() {
		    this.viewMenu = false
		},

		// The file is already in selectedFiles - opening the menu put it there - so this only
		// has to say that the user meant it, and get out of the way.
		selectFromMenu() {
		    this.picking = true;
		    this.startRange(this.selectedFiles[0]);
		    this.closeMenu();
		},
		closePasteMenu() {
			this.viewPasteMenu = false
		},
        // A box, a range or Ctrl+A picks several at once, and that has to put the drive into
        // selection mode, or the files are picked with no bar to do anything with them.
        pickFromList(files) {
            this.selectedFiles = files;
            this.picking = files.length > 0;
        },

        // Whether this file's own menu should stand down. It replaces the selection with its
        // one file, so with several picked it is a click that throws the pick away. Two things
        // it is not: at one file it names the file already picked and costs nothing, and for a
        // folder a pending cut can be pasted into it opens the paste menu instead, which names
        // the folder without touching the selection - and is how files get moved on a phone,
        // where dragging one onto a folder is not available.
        menuStandsDown(file) {
            return this.picking
                && this.selectedFiles.length > 1
                && ! this.isPasteToFolderMultiSelectAvailable(file);
        },

        // Picked by the user. A file only named by its open menu is menuTarget, and is not ticked.
        isMarked(file) {
            return this.marked.has(file);
        },
        toggleSelection(file) {
            // Whatever is in the list when nothing is being picked was put there by openMenu
            // naming the file its actions apply to, not by anyone picking it. A pick starts
            // from empty rather than adding to that - otherwise dismissing a file's menu and
            // then picking one file leaves two selected, and the one nobody chose goes into
            // whatever the selection bar is then asked to do.
            if (! this.picking)
                this.selectedFiles = [];
            this.picking = true;
            this.startRange(file);
            let index = this.selectedFiles.findIndex(selected=> selected == file)
            if (index > -1) {
                this.selectedFiles.splice(index, 1)
            } else {
                this.selectedFiles.push(file);
            }
        }

	},

};
</script>

<style>
.drive-shared-space {
    margin: 0 16px 8px;
    font-size: 0.9em;
    opacity: 0.8;
}
.drive-view {
  min-height: calc(100vh - var(--pg-banner-height, 0px));
  display: flex;
  flex-direction: column;
}

/* the view and an empty folder's drop target cross-fade as one: outside the transition
   the target held its old place through the fade, then jumped when the view swapped */
.drive-content {
  display: flex;
  flex-direction: column;
  flex: 1 1 auto;
  min-height: 0;
}

/* quick enough that the two fades read as one change: the shared half second each way
   left the area blank for a second */
.drive-swap-enter-active,
.drive-swap-leave-active {
  transition: opacity .18s ease;
}

.drive-swap-enter-from,
.drive-swap-leave-to {
  opacity: 0;
}

/* a column of its own, so the view below the header can take the height it is
   given: an empty folder's drop target fills it */
.dnd {
  display: flex;
  flex-direction: column;
  flex-grow: 1;
}

/* a click with Shift, or a box drawn from between the files, would mark what is written there */
@media (pointer: fine) {
  .dnd {
    -webkit-user-select: none;
    user-select: none;
  }
}

/* a file the arrow keys go to stays clear of the bars above it, a tile as far as the window has room */
.dnd .table__item {
  scroll-margin: 168px 0 16px;
}
.dnd .grid-card {
  scroll-margin: clamp(0px, 100vh - 290px, 120px) 0 16px;
}

/* the box drawn to pick files, under the bars */
.drive-box {
  position: fixed;
  z-index: 15;
  border: 1px solid var(--green-500);
  /* the same green, see-through */
  background-color: rgba(38, 185, 154, 0.15);
  pointer-events: none;
}

@media (max-width: 1024px) {
  #dnd {
    /* enable table scroll */
    overflow-x: auto;
  }
}
</style>
