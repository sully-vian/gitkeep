SHELL = bash
GRADLEW = ./gradlew
APP_ID = com.sully_vian.gitkeep.debug
CYAN = $(shell tput setaf 6 2>/dev/null)
RESET = $(shell tput sgr0 2>/dev/null)

SDK = $(CURDIR)/.android-sdk
# Version 24.0
CMDLINE_TOOLS = commandlinetools-linux-17093898_latest.zip
SDKMANAGER = $(SDK)/cmdline-tools/latest/bin/sdkmanager --sdk_root=$(SDK)
ADB = $(SDK)/platform-tools/adb

# 1.2.3 when the commit has the tag v1.2.3
VERSION = $(patsubst v%,%,$(shell git describe --tags --exact-match --match 'v[0-9]*' 2>/dev/null))

.PHONY: help setup build release test check format install run logs logfile notes clean

.DEFAULT_GOAL := help

help: ## Show this help message
	@rg '^([ a-zA-Z_-]+): [ a-zA-Z_-]*## (.*)$$' -r $$'$(CYAN)$$1$(RESET)\t$$2' $(MAKEFILE_LIST) | column -t -s $$'\t'

setup: ## Install Android SDK locally
	rm -rf $(SDK)/cmdline-tools
	mkdir -p $(SDK)/cmdline-tools
	curl -fL -o $(SDK)/$(CMDLINE_TOOLS) https://dl.google.com/android/repository/$(CMDLINE_TOOLS)
	unzip -q $(SDK)/$(CMDLINE_TOOLS) -d $(SDK)/cmdline-tools
	mv $(SDK)/cmdline-tools/cmdline-tools $(SDK)/cmdline-tools/latest
	rm $(SDK)/$(CMDLINE_TOOLS)
	$(SDKMANAGER) --licenses
	$(SDKMANAGER) platform-tools
	echo "sdk.dir=$(SDK)" > local.properties

build: ## Debug APK, no phone needed
	$(GRADLEW) :app:assembleDebug

release: ## Signed APK of the tagged commit, in build/
	@test -n "$(VERSION)" || { echo "The commit has no vX.Y.Z tag" >&2; exit 1; }
	@test -n "$$GITKEEP_KEYSTORE" -a -n "$$GITKEEP_KEYSTORE_PASSWORD" || { echo "Set GITKEEP_KEYSTORE and GITKEEP_KEYSTORE_PASSWORD" >&2; exit 1; }
	$(GRADLEW) :app:assembleRelease -PreleaseVersion=$(VERSION)
	mkdir -p build
	cp app/build/outputs/apk/release/app-release.apk build/gitkeep-$(VERSION).apk

test: ## JVM unit tests (no phone needed)
	$(GRADLEW) test --rerun

check: ## Static analysis: null errors (NullAway) and formatting, for every module
	$(GRADLEW) :core:compileJava --rerun :core:compileTestJava --rerun :app:compileDebugJavaWithJavac --rerun spotlessCheck

format: ## Format the Java code and organize its imports (what check expects)
	$(GRADLEW) spotlessApply

install: ## Build and install the debug APK on the phone
	$(GRADLEW) :app:installDebug

run: install ## Build, install and launch on the phone
	$(ADB) shell am start -n $(APP_ID)/com.sully_vian.gitkeep.MainActivity

logs: ## Logs from the running app
	$(ADB) logcat --pid $$($(ADB) shell pidof -s $(APP_ID))

logfile: ## The app's log file, oldest first (debug builds only)
	$(ADB) shell run-as $(APP_ID) sh -c "'cd files/logs && for f in gitkeep.1.log gitkeep.0.log; do if [ -f \$$f ]; then cat \$$f; fi; done'"

notes: ## Copy the notes repository off the phone, show its log and check it (debug builds only)
	rm -rf build/phone-notes && mkdir -p build/phone-notes
	$(ADB) exec-out run-as $(APP_ID) tar -c -C files notes | tar -x -C build/phone-notes
	git -C build/phone-notes/notes log --stat
	git -C build/phone-notes/notes fsck --strict
	@echo "Copied to build/phone-notes/notes"

clean: ## Delete build outputs
	$(GRADLEW) clean
