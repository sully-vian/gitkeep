SHELL = bash
GRADLEW = ./gradlew
APP_ID = com.sully_vian.gitkeep
CYAN = $(shell tput setaf 6 2>/dev/null)
RESET = $(shell tput sgr0 2>/dev/null)

.PHONY: help build test check format install run logs logfile notes clean

.DEFAULT_GOAL := help

help: ## Show this help message
	@rg '^([ a-zA-Z_-]+): [ a-zA-Z_-]*## (.*)$$' -r $$'$(CYAN)$$1$(RESET)\t$$2' $(MAKEFILE_LIST) | column -t -s $$'\t'

build: ## Debug APK, no phone needed
	$(GRADLEW) :app:assembleDebug

test: ## JVM unit tests (no phone needed)
	$(GRADLEW) test --rerun

check: ## Static analysis: null errors (NullAway) and formatting, for every module
	$(GRADLEW) :core:compileJava --rerun :core:compileTestJava --rerun :app:compileDebugJavaWithJavac --rerun spotlessCheck

format: ## Format the Java code and organize its imports (what check expects)
	$(GRADLEW) spotlessApply

install: ## Build and install the debug APK on the phone
	$(GRADLEW) :app:installDebug

run: install ## Build, install and launch on the phone
	adb shell am start -n $(APP_ID)/.MainActivity

logs: ## Logs from the running app
	adb logcat --pid $$(adb shell pidof -s $(APP_ID))

logfile: ## The app's log file, oldest first (debug builds only)
	adb shell run-as $(APP_ID) sh -c "'cd files/logs && for f in gitkeep.1.log gitkeep.0.log; do if [ -f \$$f ]; then cat \$$f; fi; done'"

notes: ## Copy the notes repository off the phone, show its log and check it (debug builds only)
	rm -rf build/phone-notes && mkdir -p build/phone-notes
	adb exec-out run-as $(APP_ID) tar -c -C files notes | tar -x -C build/phone-notes
	git -C build/phone-notes/notes log --stat
	git -C build/phone-notes/notes fsck --strict
	@echo "Copied to build/phone-notes/notes"

clean: ## Delete build outputs
	$(GRADLEW) clean
