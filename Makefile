# 鯨魚鍵盤 developer tasks. Run `make help` for the list. Needs JDK 21 (newer JDKs break Gradle 9.7):
# set org.gradle.java.home in ~/.gradle/gradle.properties if `java -version` says otherwise.

GRADLE  := ./gradlew --console=plain
APK_DIR := app/build/outputs/apk
IME     := com.tuxun.keyboard.debug/helium314.keyboard.latin.LatinIME

.PHONY: help
help: ## Show this help
	@grep -hE '^[a-zA-Z_-]+:.*?## ' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*?## "}; {printf "  \033[36m%-10s\033[0m %s\n", $$1, $$2}'

.PHONY: test
test: ## Unit tests; one class or pattern: make test T=ChineseComposerTest
ifdef T
	$(GRADLE) :app:testRunTestsUnitTest --tests '*$(T)*'
else
	$(GRADLE) test
endif

.PHONY: lint
lint: ## Android lint (fails on errors, like CI)
	$(GRADLE) lintRelease

.PHONY: check
check: test lint ## What CI runs before building: unit tests and lint

.PHONY: apk
apk: ## Daily-use APK (optimized, debug-signed, .debug app id): app/build/outputs/apk/fast/
	$(GRADLE) assembleFast

.PHONY: install
install: apk ## Build, install on the adb device and keep 鯨魚鍵盤 the selected keyboard
	adb install -r $(APK_DIR)/fast/*-fast.apk
	adb shell ime enable $(IME) > /dev/null
	adb shell ime set $(IME)

.PHONY: release
release: ## Signed release APK (keystore.properties or SIGNING_* variables, see app/build.gradle.kts)
	$(GRADLE) assembleRelease
	@ls $(APK_DIR)/release/*-release.apk

.PHONY: clean
clean: ## Delete build outputs
	$(GRADLE) clean
