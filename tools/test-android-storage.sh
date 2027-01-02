#!/usr/bin/env bash
set -euo pipefail

# On a failed instrumentation run, print each failing test's class, name and stack before exiting, so
# the cause is in the job log even when the uploaded report cannot be opened.
show_instrumentation_failures() {
  awk '
    { sub(/\r$/, "") }
    /^INSTRUMENTATION_STATUS: class=/ { cls = substr($0, 31) }
    /^INSTRUMENTATION_STATUS: test=/ { name = substr($0, 30) }
    /^INSTRUMENTATION_STATUS: stack=/ { stack = 1; print "FAILED " cls "#" name; print substr($0, 31); next }
    /^INSTRUMENTATION_STATUS/ { stack = 0 }
    stack && shown[cls "#" name]++ < 40 { print }
    /^(Tests run|FAILURES|OK \(|INSTRUMENTATION_RESULT|INSTRUMENTATION_CODE)/ { print }
  ' "$1" >&2
}

root=$(cd "$(dirname "$0")/.." && pwd)
serial=${1:?Pass the serial of a fresh disposable emulator}
[[ ${WEAVE_ISOLATED_EMULATOR:-} == 1 && $serial == emulator-* ]] || {
  echo 'Storage tests require explicit opt-in to a disposable emulator.' >&2; exit 1;
}
adb="${ANDROID_HOME:?ANDROID_HOME must name the SDK}/platform-tools/adb"
port=${WEAVE_TEST_ADB_PORT:-5037}
target=("$adb" -P "$port" -s "$serial")
results=${WEAVE_TEST_RESULTS:-"$root/app/build/reports/storage-integration"}
mkdir -p "$results"
# Preserve native/runner crash diagnostics too: am instrument can exit successfully while
# reporting only "Process crashed". Start before readiness to retain platform startup failures.
# This process belongs exclusively to this test invocation.
"${target[@]}" logcat -v threadtime -T 1 > "$results/logcat.txt" 2>&1 &
logcat_pid=$!
# The outer host owns the two disposable fixture grants. Instrumentation
# must not revoke its own installer AppOp before its final result is delivered.
vpn_fixture_restore_install=0
vpn_fixture_restore_activate=0
read_external_appop_mode() {
  local op=$1 output package_pattern implicit_pattern
  [[ $op == REQUEST_INSTALL_PACKAGES || $op == ACTIVATE_VPN ]] || return 1
  output=$("${target[@]}" shell cmd appops get "$product_id" "$op") || return 1
  output=${output//$'\r'/}
  [[ ${#output} -le 4096 ]] || return 1
  package_pattern="^${op}: (allow|ignore|deny|default|foreground)(;[^[:cntrl:]]*)?$"
  implicit_pattern=$'^No operations\\.\nDefault mode: (allow|ignore|deny|default|foreground)$'
  if [[ $output == 'No operations.' ]]; then
    printf '%s\n' default
  elif [[ $output =~ $implicit_pattern || $output =~ $package_pattern ]]; then
    printf '%s\n' "${BASH_REMATCH[1]}"
  else
    echo "Unexpected scoped AppOps output for $op; refusing fixture mutation." >&2
    return 1
  fi
}
restore_external_appop() {
  local op=$1 original=$2 observed
  "${target[@]}" shell cmd appops set "$product_id" "$op" "$original" || return 1
  observed=$(read_external_appop_mode "$op") || return 1
  [[ $observed == "$original" ]] || {
    echo "Fixture restoration did not recover the original $op mode." >&2
    return 1
  }
}
restore_external_vpn_fixture() {
  local failed=0
  # Restore after the child exits, even if it crashed. Do not repeat a failed
  # restoration implicitly on exit: return the failure to the caller instead.
  if [[ $vpn_fixture_restore_install == 1 ]]; then
    vpn_fixture_restore_install=0
    restore_external_appop REQUEST_INSTALL_PACKAGES "$original_install_mode" || failed=1
  fi
  if [[ $vpn_fixture_restore_activate == 1 ]]; then
    vpn_fixture_restore_activate=0
    restore_external_appop ACTIVATE_VPN "$original_activate_mode" || failed=1
  fi
  return "$failed"
}
cleanup() {
  result=$?
  if [[ $result != 0 ]]; then
    python3 "$root/tools/collect-android-failure.py" "$adb" "$port" "$serial" "$results" ||
      echo 'Failure diagnostics were incomplete; original test failure is retained.' >&2
  fi
  if ! restore_external_vpn_fixture; then
    echo 'Host-owned VPN fixture permission restoration was incomplete.' >&2
    result=1
  fi
  kill "$logcat_pid" 2>/dev/null || true
  wait "$logcat_pid" 2>/dev/null || true
  return "$result"
}
trap cleanup EXIT
python3 "$root/tools/wait-android-ready.py" "$serial" | tee "$results/readiness.txt"
# Verify the actual guest before any mutating guest operation. The current
# installer-cancellation case requires API 31+ and an external, non-FTL owner.
sdk=$("${target[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
[[ $sdk =~ ^[0-9]+$ && $sdk -ge 31 ]]
ftl=$("${target[@]}" shell settings get system firebase.test.lab | tr -d '\r')
[[ $ftl == null || $ftl == false || $ftl == 0 ]] || {
  echo 'External VPN fixture must not manage Test Lab permissions.' >&2; exit 1;
}
# The hosted AVD can suspend its display before the first Compose assertion.
# Keep the explicitly disposable device awake for both instrumentation batches.
"${target[@]}" shell svc power stayon true
"${target[@]}" shell input keyevent KEYCODE_WAKEUP
"${target[@]}" shell wm dismiss-keyguard
abi=$("${target[@]}" shell getprop ro.product.cpu.abi | tr -d '\r')
case "$abi" in arm64-v8a|armeabi-v7a|x86|x86_64) ;; *) echo 'Unsupported emulator ABI' >&2; exit 1 ;; esac
product_apk="$root/app/build/outputs/apk/debug/app-$abi-debug.apk"
test_apk="$root/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
# Resolve installed identities from the actual paired artifacts, not the source namespace.
aapt2="$ANDROID_HOME/build-tools/36.0.0/aapt2"
[[ -x $aapt2 ]] || { echo 'Android build-tools aapt2 is required.' >&2; exit 1; }
product_id=$("$aapt2" dump packagename "$product_apk")
test_id=$("$aapt2" dump packagename "$test_apk")
# This checkout builds io.weave.client.next; the current real installer case
# is pinned to that identity. Historical io.weave.client APKs must use their
# matching historical test checkout, not a mixed current fixture.
[[ $product_id == io.weave.client.next && $test_id == io.weave.client.next.test ]] ||
  { echo 'Current external fixture requires the exact .next debug/test APK identities.' >&2; exit 1; }
component="$test_id/androidx.test.runner.AndroidJUnitRunner"
if [[ -n ${WEAVE_STABLE_DEBUG_APK:-} ]]; then
  [[ $("$aapt2" dump packagename "$WEAVE_STABLE_DEBUG_APK") == "$product_id" ]]
  printf '%s\n' "${WEAVE_STABLE_DEBUG_REF:?Published source ref required}" > "$results/control-ref.txt"
  # Both are clean installs on the same explicitly disposable AVD. This is an ABI-matched
  # rebuild of the published source, not the signed ARM64 binary or an upgrade assertion.
  smoke_start() {
    local phase=$1 apk=$2 attempt
    "${target[@]}" install "$apk" > "$results/$phase-install.txt"
    "${target[@]}" shell am start -W -n "$product_id/io.weave.client.MainActivity" > "$results/$phase-launch.txt"
    for attempt in {1..25}; do
      "${target[@]}" shell dumpsys window > "$results/$phase-window.txt"
      if grep -F 'mCurrentFocus=' "$results/$phase-window.txt" | grep -Fq "$product_id/"; then
        "${target[@]}" exec-out screencap -p > "$results/$phase-startup.png"
        "${target[@]}" uninstall "$product_id" > "$results/$phase-cleanup.txt"
        return 0
      fi
      sleep 1
    done
    echo "App did not own the foreground during the $phase smoke; see the preserved window and logs." >&2
    return 1
  }
  smoke_start stable "$WEAVE_STABLE_DEBUG_APK"
  smoke_start candidate "$product_apk"
fi
"${target[@]}" install -r "$product_apk"
"${target[@]}" install -r "$test_apk"
"${target[@]}" shell pm list instrumentation "$product_id" | tr -d '\r' |
  grep -Fx "instrumentation:$component (target=$product_id)" > \
  "$results/instrumentation-registration.txt"
# ART verification of cold APKs can exhaust the process-start deadline under software
# emulation. Do the same verification first, without disabling checks or clearing data.
python3 "$root/tools/verify-android-test-code.py" "$adb" "$port" "$serial" "$results" "$product_id" "$test_id"
classes=io.weave.client.ui.SavedReloadIntegrationTest,io.weave.client.subscription.SubscriptionRefreshReviewIntegrationTest,io.weave.client.subscription.SubscriptionStoreIntegrationTest,io.weave.client.data.CrossProcessSettingsIntegrationTest,io.weave.client.routing.RemoteRuleSetStoreIntegrationTest,io.weave.client.subscription.SubscriptionTransferIntegrationTest,io.weave.client.transfer.BackupRestoreIntegrationTest,io.weave.client.data.ProfileRecoveryIntegrationTest,io.weave.client.ui.StartupRecoveryIntegrationTest
classes+=,io.weave.client.subscription.SubscriptionFocusedReadIntegrationTest
classes+=,io.weave.client.subscription.QrImageReaderIntegrationTest#largePhotoAndOwnedBitmapDecodeTheSameUnicodePayload
classes+=,io.weave.client.subscription.QrImageReaderIntegrationTest#capturedProviderImageIsOpenedOnceAndUnknownOversizeIsRejected
classes+=,io.weave.client.subscription.QrLumaIntegrationTest#imageStripsMatchKotlinAndRespectOutputBoundaries
classes+=,io.weave.client.subscription.QrLumaIntegrationTest#importsLargePngAndComparesLuminancePathsOnArt
classes+=,io.weave.client.transfer.DavIncomingStageAndroidTest#realAtomicFilesKeepOldAndNewVersionsAcrossFailedAndConfirmedPublication
instrument_args=(-e weaveIsolatedEmulator 1 -e class "$classes")
slow_timing=()
if [[ ${WEAVE_HOSTED_SLOW_TIMING:-} == 1 ]]; then
  slow_timing=(-e weaveHostedSlowTiming 1)
fi
"${target[@]}" shell am instrument -w -r "${instrument_args[@]}" ${slow_timing[@]+"${slow_timing[@]}"} \
  "$component" 2>&1 | tee "$results/instrumentation.txt" | awk '
    /^INSTRUMENTATION_STATUS: (class|current|test)=[A-Za-z0-9_.$]+\r?$/ ||
    /^INSTRUMENTATION_STATUS_CODE: -?[0-9]+\r?$/ { print; fflush() }
  '
if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED' "$results/instrumentation.txt" ||
   ! grep -Eq '^OK \([1-9][0-9]* tests?\)' "$results/instrumentation.txt"; then
  echo "Storage instrumentation failed; see the preserved instrumentation receipt." >&2
  exit 1
fi
grep -E '^Time:|^OK \(' "$results/instrumentation.txt"
python3 "$root/tools/verify-android-storage-roster.py" "$root/tools/android-storage-test-roster.txt" "$results/instrumentation.txt"

for node_case in crossSourceTagsAreEncryptedAtomicAndStableAcrossSameSourceRefresh \
  staleBatchTagUndoCannotOverwriteALaterIdenticalLabel \
  batchManualRenamePreservesIdsSecretsAndRejectsStaleRowsAtomically \
  concurrentFirstReadCannotReplaceAPublishedCommit \
  staleQueueSkipsDeletedAndManuallyRefreshedSourcesWithoutHttp \
  disabledOrMeteredDuringRefreshNeverAppliesPendingData \
  unchangedProviderResponseUpdatesQuotaWithoutRestartingTheTunnelOrInvalidatingPins \
  refreshWithoutAnyRemovedIdentityNeverLoadsPinStores \
  incompleteCounterReceiptKeepsQuotaAlertWhileExpiryAdvances; do
  grep -Fx "INSTRUMENTATION_STATUS: test=$node_case" "$results/instrumentation.txt"
done

# Run these separately so product flows and the storage/recovery tests each retain a receipt.
# The stock Intel emulator can return no active accessibility window. Exercise the visible
# chooser control here; the focused physical Back case is a separate opt-in device test.
routing_classes=io.weave.client.ui.PrimaryFlowRegressionTest
routing_classes+=,io.weave.client.ui.MainActivityRoutingJourneyTest#addingAnApplicationWaitsForAnExplicitRoutingPolicy
routing_classes+=,io.weave.client.ui.MainActivityRoutingJourneyTest#notificationEntryAndDialPersistTheUserChoicesAcrossActivityRecreation
routing_classes+=,io.weave.client.ui.WeaveAdaptiveControlsTest
routing_classes+=,io.weave.client.ui.HomeHeroGeometryTest#heroActionsKeepTheirCallbacksAndEnabledState
routing_classes+=,io.weave.client.ui.HomeHeroGeometryTest#brokenAndOfflineLinesOfferDifferentActionsAndRecover
routing_classes+=,io.weave.client.ui.ToolRestorationTest
routing_classes+=,io.weave.client.ui.HomeHeroGeometryTest#narrowHomeFeedbackLeavesBothControlsTouchableAtLargeFont
routing_classes+=,io.weave.client.ui.ProductFlowVisualTest#bodySwipeStepsAndDockFollowsTheFingerWithoutCommittingCancelledDrags
routing_classes+=,io.weave.client.ui.ProductFlowVisualTest#reversingFastVerticalFlingsDoesNotNavigateOrLoseTheHomeActions
routing_classes+=,io.weave.client.ui.ProductExperienceUiTest#compactSettingsFitAndTabDragsCanBeCancelled
routing_classes+=,io.weave.client.ui.SessionTrafficRingTest#totalFollowsTheTunnelAndTheBreakdownTracksBothDirections
routing_classes+=,io.weave.client.ui.ExternalImportOwnershipUiTest#pastedSubscriptionNameNeverCommitsHalfAnEmoji
routing_classes+=,io.weave.client.ui.WeaveEntranceDeviceTest
routing_classes+=,io.weave.client.ui.NetworkSettingsSaveIntegrationTest
routing_classes+=,io.weave.client.ui.FirstImportIntegrationTest
routing_classes+=,io.weave.client.ui.SubscriptionPickerUnavailableTest
routing_classes+=,io.weave.client.ui.StyledShareIntegrationTest
routing_classes+=,io.weave.client.ui.LargeNodePickerIntegrationTest
routing_classes+=,io.weave.client.ui.PackagedAppLocaleIntegrationTest
routing_classes+=,io.weave.client.ui.QuickMigrationIntegrationTest
routing_classes+=,io.weave.client.ui.SubscriptionAutoUpdateLayoutTest
routing_classes+=,io.weave.client.ui.LocalizedSettingsLayoutTest
routing_classes+=,io.weave.client.ui.VpnShortcutConfirmationIntegrationTest
routing_classes+=,io.weave.client.core.engine.MihomoProviderIntegrationTest#chainedProfileTransfersBytesThroughThreeIndependentRelays
routing_classes+=,io.weave.client.core.engine.WeaveNetworkingIntegrationTest,io.weave.client.core.engine.RoutingExtrasConfigTest,io.weave.client.core.engine.ShareGrantNativeIntegrationTest
routing_classes+=,io.weave.client.core.engine.DnsPathNativeIntegrationTest
routing_classes+=,io.weave.client.core.engine.MihomoStartupConfigurationTest
routing_classes+=,io.weave.client.core.vpn.TrustedLanIntegrationTest#trustedConfigBindsOnlySelectedAddressesAndKeepsSystemHttpOnLoopback
routing_classes+=,io.weave.client.core.vpn.HotspotScopedGrantsTest#onlyEndpointSpecificGuestsMayUseThePersonalHotspot
routing_classes+=,io.weave.client.ui.HotspotDeviceManagementUiTest#offlineDevicePageCanRevokeAnEarlierGatewayWithoutExposingCredentials
routing_classes+=,io.weave.client.core.share.ShareGuideServerTest#thePageFollowsItsAccountAndTheReceiversLanguage
routing_classes+=,io.weave.client.core.share.ShareGuideServerTest#aHotspotShareServesOnlyItsOwnGrantsAndStopsWithSharing
routing_classes+=,io.weave.client.core.share.ShareGuideServerTest#acceptedPartialRequestsAreRetiredWhenSharingChangesOrStops
routing_classes+=,io.weave.client.core.share.ShareGuideServerTest#silentClientsCannotBlockThePageForLong
"${target[@]}" shell am instrument -w -r ${slow_timing[@]+"${slow_timing[@]}"} -e isolatedRoutingTest true -e class "$routing_classes" \
  "$component" > "$results/routing-instrumentation.txt" 2>&1
# Includes the native startup matrix and the cancellable recovery control.
expected_routing_tests=67
grep -Fx "OK ($expected_routing_tests tests)" "$results/routing-instrumentation.txt" || {
  printf 'Expected %s passing routing tests; instrumentation summary:\n' "$expected_routing_tests" >&2
  grep -E '^OK \(|^Tests run:' "$results/routing-instrumentation.txt" >&2 || true
  show_instrumentation_failures "$results/routing-instrumentation.txt"
  exit 1
}
awk -v expected="$expected_routing_tests" '
  /^INSTRUMENTATION_STATUS_CODE: 1\r?$/ { started++ }
  /^INSTRUMENTATION_STATUS_CODE: 0\r?$/ { passed++ }
  /^INSTRUMENTATION_STATUS_CODE: -[0-9]+\r?$/ { unsuccessful++ }
  END {
    printf "Routing journeys: %d started, %d passed, %d unsuccessful\n", started, passed, unsuccessful
    exit !(started == expected && passed == expected && unsuccessful == 0)
  }
' "$results/routing-instrumentation.txt"

# Verify the installed manifest through PackageManager without launching a subscription or VPN.
"${target[@]}" shell am instrument -w -r -e class io.weave.client.subscription.ExternalImportDispatchTest \
  "$component" > "$results/import-dispatch-instrumentation.txt" 2>&1
grep -Fx "OK (3 tests)" "$results/import-dispatch-instrumentation.txt"
awk '
  /^INSTRUMENTATION_STATUS_CODE: 1\r?$/ { started++ }
  /^INSTRUMENTATION_STATUS_CODE: 0\r?$/ { passed++ }
  /^INSTRUMENTATION_STATUS_CODE: -[0-9]+\r?$/ { unsuccessful++ }
  END { exit !(started == 3 && passed == 3 && unsuccessful == 0) }
' "$results/import-dispatch-instrumentation.txt"

# Extra isolated interaction cases; keep the existing storage, routing and manifest receipts unchanged.
quality_cases=(
  io.weave.client.ui.LanConfirmationOverflowUiTest#overlongConfirmationDisablesImportAndCorrectionSubmitsExactlySixDigits
  io.weave.client.ui.DiagnosticsHomeUiTest#stretchesStayOnTheCircleCentersWhenLabelsWrap
  io.weave.client.ui.DiagnosticsHomeUiTest#toolsThatNeedAConnectionOfferIt
  io.weave.client.ui.LiveConnectionUiTest#summaryNeverLeavesTheCountOnItsOwnAtLargeFont
  io.weave.client.ui.LiveConnectionUiTest#latencyAndTrafficStayLeftToRightInNarrowRtlRows
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#structuredLogTimeAndLegacyPayloadShareTheSameExportFilter
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#trustedSwitchShowsTheSelectedAccessPointOnlyWhenEnabled
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#wifiNotificationOffersConnectOnlyForAppOwnedPauses
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#trafficFiltersKeepTheNodeAxisLast
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#widgetFitsAtLargeFontInAllLanguages
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#countdownKeepsCancelAndDisconnectWhileRespectingSystemOwnership
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#wifiPauseHasIndependentEncryptedCrossProcessStorage
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#controlHasSeparateExactGrantAndRejectsUnpairedCalls
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#enablingAndRemovingNodeHistoryPreservesLegacyRouteTotals
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#liveTableUsesLargerBoundWithExplicitOverflow
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#defaultLiveAndAppReadsShareOnlyExactSocketOwners
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#existingFakeSocketsRequireVpnAndExactEndpointsOnBothReads
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#groupReadsCountAndShareAndOnlyShowsMissingCoverage
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#applyingTimerReturnsToHomeOnlyAfterSuccess
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#timerAndPauseCrossIpcWithoutNetworkIdentifiers
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#widgetShowsSpeedAndExitForBothWidths
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#logPreviewNeverIncludesRawContent
  io.weave.client.ui.GuardResumeStatusUiTest#timelineShowsRecoveryAndKeepsUnknownLegacyDuration
  io.weave.client.ui.NetworkRuleEditorTest#temporaryDomainUsesSelectedExpiryAndShowsRemainingTime
  io.weave.client.ui.RoutingExtrasUiTest#customServiceCanBeAddedAndFoundWithoutDownloading
  'io.weave.client.ui.PowerToolsUiTest#connectionUsesAndroidPublicSuffixList'
  'io.weave.client.ui.PowerToolsUiTest#ruleExchangeWaitsForExitAndShowsConflicts'
  io.weave.client.ui.RoutingExtrasUiTest#aServiceGetsItsExitAndShowsWhatOverridesIt
  io.weave.client.ui.RoutingExtrasUiTest#aDomainIsLookedUpAndListsAreUpdatedAndRolledBack
  io.weave.client.ui.RoutingExtrasUiTest#duplicatesAreListedBeforeTheyAreMerged
  io.weave.client.ui.RoutingExtrasUiTest#anOverrideIsCheckedBeforeItCanBeSaved
  io.weave.client.ui.RoutingExtrasUiTest#aBrokenOverrideCanStillBeTurnedOffOrRemoved
  io.weave.client.ui.RoutingExtrasUiTest#anOpenVpnFileAsksForItsAccount
  'io.weave.client.ui.PowerToolsUiTest#packagePlanRequiresExplicitDestinationAndExcludesUnknownApps'
  'io.weave.client.ui.PowerToolsUiTest#groupSpansSubscriptionsOnlyAfterReview'
  'io.weave.client.ui.PowerToolsUiTest#failedSubscriptionRetriesWithoutReplayingSuccess'
  'io.weave.client.ui.PowerToolsUiTest#invalidBatchCannotCommitAndValidRulesRequireApply'
  'io.weave.client.ui.PowerToolsUiTest#ruleWorkshopPreservesIndependentDraftsAcrossTabs'
  io.weave.client.ui.LibraryToolsUiTest#confirmMatchingOnly
  io.weave.client.ui.LibraryToolsUiTest#compareCapsSelectionAndAllowsReplacement
  io.weave.client.ui.LibraryToolsUiTest#groupDrillDownAndReturn
  io.weave.client.ui.LibraryToolsUiTest#filterAndFoldLogWithoutRestarting
  io.weave.client.ui.LibraryToolsUiTest#peakDayCrossesMonthAndKeepsPinnedDate
  io.weave.client.ui.LibraryToolsUiTest#trafficCalendarShowsAllMeasuredRoutesForSelectedDay
  io.weave.client.ui.TrafficCalendarLocaleUiTest#trafficWeekLayoutFollowsAppResourcesNotSystemLanguage
  io.weave.client.ui.ManualNodeSaveUiTest#pendingSaveDisablesManualOptionsAndFailureRestoresThem
  io.weave.client.ui.ManualNodeSaveUiTest#pendingShadowsocksSaveDisablesCipherAndFailureRestoresIt
  io.weave.client.core.vpn.AlwaysOnPolicyDeviceTest#quickSettingsAndWidgetChooseSettingsForASystemManagedSession
  io.weave.client.ui.DiagnosticSummaryUiTest#browserProbeWithNoCandidatesDisplaysUnknownAndRetainsScope
  io.weave.client.ui.DiagnosticSummaryUiTest#browserCheckIsDisabledWithoutAnEligibleTunnel
  io.weave.client.ui.DiagnosticSummaryUiTest#browserProbeRetiresCanceledCallbacksAndAllowsRetryAfterSameRevisionPathLoss
  io.weave.client.ui.DiagnosticSummaryUiTest#deniedClipboardLeavesDiagnosticPreviewOpenForRetry
  io.weave.client.core.vpn.AlwaysOnPolicyDeviceTest#stateDistinguishesAlwaysOnFromLockdownAndUnknown
  io.weave.client.core.vpn.AlwaysOnPolicyDeviceTest#notificationOnlyOffersDisconnectForUserControlledConnections
  io.weave.client.ui.LocalEvidenceJourneyTest#androidLinkMarksObservedPortalAndKeepsUnavailablePrivateDnsUnknown
  io.weave.client.core.diagnostics.AndroidLinkObservationTest#portalObservationAndMissingPropertiesAreKeptSeparate
  io.weave.client.core.diagnostics.AndroidLinkObservationTest#missingAndUnsupportedPrivateDnsAreNotReportedAsOff
  io.weave.client.ui.SettingsScreenUiTest#updateWebsiteIsReachableInHelpAndRequiresAnExplicitTap
  io.weave.client.ui.SettingsScreenUiTest#searchNarrowsEveryGroupAndSwatchesApplyAPalette
  io.weave.client.ui.RoutesScreenUiTest#insertionAndReorderKeepTheScrollPositionAndOpenTheRightApp
  io.weave.client.ui.RoutesScreenUiTest#supersededLargeRouteSearchDropsOldLazyKeysAndKeepsTheSearchFieldUsable
  io.weave.client.ui.SubscriptionsScreenUiTest#largeLibraryRetainsItsUnfilteredAnchorAndRemovesSupersededChoices
  io.weave.client.ui.DeviceFeedbackUiTest#connectionActionsAreContextualAndNotSettingsNavigation
  io.weave.client.ui.LinkHistoryUiTest#disabledToPopulatedToClearedToDisabledViaRealControls
  io.weave.client.ui.LinkHistoryUiTest#prunedPageDoesNotReturnWhenHistoryGrowsAgain
  io.weave.client.core.diagnostics.LinkHistoryStorageTest#corruptHistoryIsNotConsentAndCanBeErasedBeforeRestart
  io.weave.client.ui.ProductGuideUiTest#guestPairingOpensTheLimitedGrantDraftBeforeCreatingCredentials
  io.weave.client.ui.DiagnosticSummaryUiTest#failedResolverQueryDoesNotMisreportTheTunnelAsDisconnected
  io.weave.client.ui.DiagnosticSummaryUiTest#unavailableDnsDoesNotShowAnAnswerFromAnEarlierRun
  io.weave.client.ui.ProductGuideUiTest#guideOpensTheSelectedTask
  io.weave.client.ui.ProductGuideUiTest#disabledShareStatesItAndShowsNoPairingSecrets
  io.weave.client.ui.DiagnosticSummaryUiTest#nativeDnsPageShowsObservedAnswerAndKeepsResolverAddressPrivate
  io.weave.client.ui.DiagnosticSummaryUiTest#overviewArcAndLabelSelectOneCardAndOpenTheOriginalDetail
  io.weave.client.ui.DiagnosticSummaryUiTest#firstDnsCheckLabelsAndRunsOnlyThatSection
  io.weave.client.ui.MainActivityRoutingJourneyTest#addingFromEmptyBlockCategoryWritesTheChosenAppWithoutAnExitPicker
  io.weave.client.ui.ShareGrantPickerUiTest#onlyTheLatestLargeShareGrantQueryHasSelectableNodes
  io.weave.client.ui.update.NextReleaseFeedTest#matchesOnlyTheUploadedNextArm64Apk
  io.weave.client.ui.update.NextReleaseFeedTest#skipsIncompleteUnrelatedAssets
  io.weave.client.ui.update.NextReleaseFeedTest#ignoresObsoleteReleasesAndKeepsSameVersionBuilds
  io.weave.client.ui.update.NextReleaseFeedTest#findsHighestSemverAcrossPagesWithIncompleteOrUnrelatedReleases
  io.weave.client.ui.update.NextReleaseFeedTest#refusesToReportCurrentOrOfferAnUpdateFromATruncatedFeed
  io.weave.client.ui.update.NextReleaseFeedTest#conflictingSignedLookingAssetsAreNotAnUpdate
  io.weave.client.ui.update.NextUpdateOptOutTest#manualRefreshRetainsOnlyAStillAvailableVerifiedDownload
  io.weave.client.ui.update.NextUpdateOptOutTest#manualRefreshRemovesAnOutdatedAutomaticNotice
  io.weave.client.ui.update.NextUpdateOptOutTest#evictedUpdateCanBeDownloadedAgainWithoutClosingSettings
  io.weave.client.ui.update.NextUpdateOptOutTest#optingOutCancelsAnActiveCheckAndStillPermitsManualChecks
  io.weave.client.ui.update.NextUpdateOptOutTest#failedExportKeepsVerifiedDownloadAndOnlyMatchingInstallResultUnlocksIt
  io.weave.client.ui.update.NextUpdateOptOutTest#stalePickerResultDoesNotTouchDocumentProvider
  io.weave.client.ui.update.NextUpdateOptOutTest#onlyVerifiedExplicitChoiceIsHandedOffOnceAndCancelledInstallReusesDownload
  io.weave.client.ui.ProductExperienceUiTest#settingsRestoresCategoryAndSearchScrollWithoutTreatingRestoreAsNavigation
  io.weave.client.ui.ProductExperienceUiTest#configurationOverrideAndDuplicatesOpenFromTheSettingsTheyBelongTo
  io.weave.client.ui.ProductExperienceUiTest#androidBackRetiresDnsChildPanelWithoutClosingSettingsOrCancellingProbe
  io.weave.client.ui.MonetThemeUiTest#paintingIsSharedAcrossPagesAndLeavingRestoresStatusIcons
  io.weave.client.ui.MonetThemeUiTest#packagedPaintingsKeepTheirGlazeWithinSixtyPercent
  io.weave.client.ui.NextUpdateUiTest#feedAndVerificationFailuresHaveDistinctRecoveryAndNoUnsafeInstall
  io.weave.client.ui.NextUpdateUiTest#debugBuildShowsLocalizedExplanationAndNoDownloadAction
  io.weave.client.ui.NextUpdateUiTest#cancellingTheSavePickerStillAllowsCheckingForUpdates
  io.weave.client.ui.NextUpdateUiTest#cancellingDownloadPreventsHandoffAndAllowsRetry
  io.weave.client.ui.NextUpdateUiTest#oneTapDownloadsAndHandsOffWithoutASecondInstallTap
  io.weave.client.ui.RoutesScreenUiTest#routeSearchKeyboardCanCloseWithoutChangingTheResult
  io.weave.client.ui.SubscriptionLibraryUiTest#finishingSubscriptionSearchHidesKeyboardButKeepsTheResult
  io.weave.client.ui.SubscriptionLibraryUiTest#newerReviewOrSuccessRetiresTheOldFailedOnlyAction
  io.weave.client.ui.SubscriptionLibraryUiTest#retryNoticeTracksRenamesDeletionsAndLocalReplacementsAcrossSearch
  io.weave.client.ui.SubscriptionDetailScrollTest#cancellingDeleteReturnsToTheSameNodeInTheDetailList
  io.weave.client.ui.SubscriptionDetailScrollTest#newDetailsRevisionKeepsRenameDraftAndRejectsBlankNames
  io.weave.client.ui.SubscriptionDetailScrollTest#savingNameKeepsUnsubmittedSourceUrlUntilSourceOrProviderChanges
  io.weave.client.ui.SubscriptionDetailScrollTest#pendingCatalogKeepsRenameDraftWithoutReportingEmptySearchResults
  io.weave.client.ui.ConnectionAuditUiTest#visibleExitLabelSearchSelectsTheRightProviderNode
  io.weave.client.ui.ConnectionAuditUiTest#deepExitListKeepsTheSearchInReachAndOpensAtTheChosenNode
  io.weave.client.ui.ConnectionAuditUiTest#primaryActionAccessibilityTracksConnectedStateOnOneActionNode
  io.weave.client.ui.SubscriptionDetailScrollTest#subscriptionSearchFindsDisplayedOrdinalAndRawProtocol
  io.weave.client.ui.SubscriptionDetailScrollTest#hiddenRowsRemainReachableAndAliasesMatchOriginalNames
  io.weave.client.ui.SubscriptionDetailScrollTest#compactNodeActionsPreserveAllCallbacksAndDisabledUdpAtLargeFont
  io.weave.client.ui.LargeNodePickerIntegrationTest#narrowPrefixSurvivesAHealthReorderWithoutFlashingAnEmptyList
  io.weave.client.ui.NetworkRuleEditorTest#fullAppListCanReplaceTheExactKeyButCannotAppend
  io.weave.client.ui.NetworkRuleEditorTest#fullDnsListCanReplaceOnlyAnExistingDomain
  io.weave.client.ui.NetworkRuleEditorTest#longPasteCannotCreateARuleForADifferentDomain
  io.weave.client.ui.NetworkRuleEditorTest#longProbeUrlCannotSaveItsValidPrefix
  io.weave.client.ui.NetworkProfilesUiTest#appCategoryAndQueryChooseOnlyVisibleRows
  io.weave.client.ui.NetworkProfilesUiTest#appPickerRefreshDoesNotExpandBatchScopeWhenCategoryDisappears
  io.weave.client.ui.NetworkProfilesUiTest#appPickerBackspaceUsesCurrentCatalogForBatch
  io.weave.client.ui.NetworkProfilesUiTest#appPickerShowsLimitAndNeverSilentlyTruncatesMatches
  io.weave.client.ui.NetworkProfilesUiTest#appPickerReviewsExplicitChoicesAcrossFiltersAndDropsRemovedApps
  io.weave.client.ui.NetworkProfilesUiTest#appPickerResetsToFirstResultWhenQueryOrCategoryChanges
  io.weave.client.ui.NetworkProfilesUiTest#savingEarlierSettingsKeepsNewerDraftAndRequiresAnotherTap
  io.weave.client.ui.NetworkProfilesUiTest#failedOrRetiredProfileSaveCannotCloseNewEditor
  io.weave.client.ui.NetworkProfilesUiTest#reloadFailureKeepsLaterEditsSaveableAgainstPersistedRevision
  io.weave.client.ui.RouteIconLegibilityDeviceTest#transparentBrandPixelsKeepTheirInkAndTheirMatteAcrossThemes
  io.weave.client.ui.RouteIconLegibilityDeviceTest#offGridThinStrokesStillInfluenceTheMatteWhenOneGridPixelIsVisible
  io.weave.client.ui.HomeMotionScaleTest#followsReducedMotionWithoutRecreatingThePage
  io.weave.client.ui.HomeMotionScaleTest#reducedMotionKeepsTheFailedTipVisibleOnColdOpenAndRetry
  io.weave.client.ui.LogTailScrollTest#clearingLiveLogsDetachesTheOldProducerAndShowsOnlyNewRows
  io.weave.client.ui.ObservationUiRegressionTest#flowFiltersToggleAndCloseOnlyTheChosenSocketFromItsSheet
  io.weave.client.ui.ObservationUiRegressionTest#compactControlsLeaveAListViewportAndTheirFinalActionReachable
  io.weave.client.ui.ObservationUiRegressionTest#overviewAndStateAreValidRowIdsAndFilterKeepsTheCorrectRowAction
  io.weave.client.ui.ObservationUiRegressionTest#aFailedRefreshDisablesActionsOnTheLastDisplayedSnapshot
  io.weave.client.ui.ObservationUiRegressionTest#pendingTotalsAreAbsentAndPausingSurvivesRecreation
  io.weave.client.ui.ObservationUiRegressionTest#logFailureIsNotRestoredAsAUserPause
  io.weave.client.ui.ObservationUiRegressionTest#pausedLogViewerStaysPausedAcrossLevelChangesAndRecreation
  io.weave.client.ui.ObservationUiRegressionTest#appPickerPasteDoesNotSplitSupplementaryCharacters
  io.weave.client.ui.ObservationUiRegressionTest#historyLoadingDoesNotClaimOffAndRotationKeepsBothFilters
  io.weave.client.ui.LogTailScrollTest#draggingRetainsTheViewportAndJumpResumesTailFollowing
  io.weave.client.ui.LogTailScrollTest#changingLevelRetiresOldRowsAndLegendBeforeTheNewStreamPublishes
  io.weave.client.ui.LogTailScrollTest#repeatedTailAtCapacityFollowsAgainAndClearedPausedRowsStayGone
  io.weave.client.ui.SensitiveClipboardAccessTest#unavailableClipboardDoesNotCrashOrReportSuccess
  io.weave.client.ui.SensitiveClipboardAccessTest#policyDeniedClipboardDoesNotCrashOrReportSuccess
  io.weave.client.ui.LocalEvidenceJourneyTest#hostsPreviewIsDiscardedOnEditAndDismissal
  io.weave.client.ui.LocalEvidenceJourneyTest#resolverHistorySavesOnlyAfterAnExplicitClickAndClears
  io.weave.client.ui.LocalEvidenceJourneyTest#linkRefreshChangesOnlyLocalEvidence
  io.weave.client.ui.LocalEvidenceJourneyTest#trafficConsentWideningAndReenableCannotRestoreOldRows
  io.weave.client.ui.AppearanceExchangeUiTest#receiverMustCompareFingerprintBeforeApplyingAndCanUndoAndForget
  io.weave.client.ui.AppearanceExchangeUiTest#platformSignerSurvivesReloadWithoutExportingPrivateBytes
  io.weave.client.core.ipc.TaskerStatusProviderIntegrationTest#onlyTheExactStatusPathCanBeGrantedAndUnpairedQueryIsDenied
  io.weave.client.ui.CustomGroupRestoreOwnershipUiTest#editorSendsOpeningEpochAndKeepsDraftUntilDurableSuccess
  io.weave.client.ui.CustomGroupRestoreOwnershipUiTest#explicitlyRemoveAnUnlistedMemberWithoutRebuildingTheGroup
  io.weave.client.ui.CustomGroupRestoreOwnershipUiTest#fullDraftRemainsSaveableAndAllowsAnAccessibleOneForOneReplacement
  io.weave.client.ui.AppIconCacheDeviceTest#fullSizeAndMissingRouteBadgesCannotAccumulateUnboundedPixelsOrKeys
  io.weave.client.ui.ExactBindingPreviewUiTest#ninthSourceShowsItsOwnBindingsWithoutEditing
  io.weave.client.ui.ManualBatchDialogTest#selectedRowsAndOnlyExplicitTagChangesReachSave
  io.weave.client.core.engine.ManualSocksNodeIntegrationTest#encryptedCreateAndEditRouteTheSameStableNodeToTwoLocalTcpRelays
  io.weave.client.ui.QuickStartUiTest#directModeDoesNotOfferOrCelebrateAProxyConnection
  io.weave.client.ui.LiveConnectionUiTest#appInstalledAfterTheConnectionIsNotItsOwnerOrASearchMatch
  io.weave.client.ui.LiveConnectionUiTest#largeLiveSearchDoesNotFlashLoadingWhenOnlyCountersChange
  io.weave.client.ui.LiveConnectionUiTest#disconnectedSessionDiscardsRowsAndDoesNotPollAnIdleCore
  io.weave.client.ui.LiveConnectionUiTest#pauseRetainsRowsAndBulkCloseRequiresConfirmation
  io.weave.client.core.diagnostics.TraceTransportTest#emptyPartialAndFullPagesKeepTheirOrderAndFieldsAcrossParcel
  io.weave.client.core.diagnostics.TraceTransportTest#malformedColumnsNeverJoinUnrelatedPortsAndApps
  io.weave.client.core.diagnostics.TraceTransportTest#currentOwnerRequiresUniqueVisiblePackageAndCompatibleInstallationTime
  io.weave.client.ui.RouteLensResultOwnershipTest#errorsAndRepeatedSubmissionsAreBroughtIntoViewAndLiveDataIsSeparate
  io.weave.client.ui.RouteLensResultOwnershipTest#evenTheLastLiveActionFitsANarrowEnglishDialogWithLargeText
  io.weave.client.ui.RouteLensResultOwnershipTest#liveObservationsNeverFlashTheDefaultOrARejectedSavedExit
  io.weave.client.ui.RouteLensResultOwnershipTest#unconfiguredOwnerOpensSimulationButSharedOrReassignedIdsStayReadOnly
  io.weave.client.ui.RouteLensResultOwnershipTest#englishExplanationTranslatesRuleAndPreservesCustomExitName
  io.weave.client.ui.RouteLensResultOwnershipTest#changingIpInvalidatesThePreviousExplanationUntilTheNextExplicitRun
  io.weave.client.ui.AppIconCacheDeviceTest#warmReentryAndSizeChangeNeverReuseAnotherKeysBitmap
  io.weave.client.ui.CustomGroupLargeSearchUiTest#onlyLatestLargeCatalogQueryOwnsSelectableRows
  io.weave.client.ui.CustomGroupLargeSearchUiTest#liveFilterPreviewsOnlyCurrentMatchesBeforeAllowingSave
  io.weave.client.core.engine.DynamicGroupConfigTest#savedNestedGroupFollowsProviderRefreshAndFailsClosedWhenLastMatchDisappears
  io.weave.client.ui.ProbeHistoryJourneyTest#manualHistoryStartsOffAndClearsWithoutAcceptingLateWrites
  io.weave.client.ui.ProbeHistoryFilterUiTest#pendingTransportReadDoesNotShowRowsFromPreviousFilter
  io.weave.client.ui.ProbeHistoryFilterUiTest#returningToOriginalTransportWaitsForNewReceipt
  io.weave.client.ui.QuotaCycleDraftUiTest#cycleDayDraftSurvivesRecreationWithoutChangingSavedDay
  io.weave.client.ui.QuotaCycleDraftUiTest#pendingCycleSaveStaysOwnedAfterRowLeavesAndReenters
  io.weave.client.ui.GuardResumeStatusUiTest#resumingShowsCheckingRatherThanStaleBatteryExemption
  io.weave.client.data.RoutingPresetsStoreIntegrationTest#twoLocalSlotsPersistAndPriorPresetCanRestoreTheFourActiveFields
  io.weave.client.data.RoutingPresetsStoreIntegrationTest#manualSettingsChangeCannotBeReplacedByAnOlderReview
  io.weave.client.policy.PolicyModuleImportIntegrationTest#onlyStrictTypedDeclarativeDataPasses
  io.weave.client.policy.PolicyModuleImportIntegrationTest#previewCannotWriteOrReplaceANewerInstalledModule
  io.weave.client.policy.PolicyModuleImportIntegrationTest#higherVersionNeedsSameSigningKeyAndSignedRestoreCannotRollBack
  io.weave.client.policy.PolicyModuleImportIntegrationTest#malformedCidrCannotBeImportedAndLegacyModulesRemainRecoverable
  io.weave.client.ui.PrimaryActionLightDeviceTest#onlyTheConnectingStateMovesTheArcAndGeometryFollowsSizeChanges
  io.weave.client.ui.SparklineCacheTest#replacingTrafficSamplesInvalidatesTheCachedArea
  io.weave.client.ui.TrafficHistoryRecoveryTest#temporaryReadFailureCanRetryWithoutRotatingConsentOrLosingOlderRows
  io.weave.client.ui.TrafficHistoryRecoveryTest#sameDayConsentChangeResetsLiveSamplingAndEnablesWithoutReopeningScreen
  io.weave.client.ui.SubscriptionLibraryUiTest#subscriptionOptionsValidatePrivateFieldsAndRequireConnectionForRetry
  io.weave.client.ui.SubscriptionLibraryUiTest#literalSuggestionsAndHiddenCountFollowThisSubscription
  io.weave.client.ui.SubscriptionLibraryUiTest#unreadableOptionsOfferResetWithoutInventingSuggestions
  io.weave.client.ui.SubscriptionLibraryUiTest#holdingTheDragAtTheEdgeMovesBeyondTheInitialViewport
  io.weave.client.ui.SubscriptionLibraryUiTest#reorderWithAccessibleButtonsAndRestoreDraft
  io.weave.client.ui.SubscriptionLibraryUiTest#dragHandleMovesTheSelectedSubscription
  io.weave.client.ui.SubscriptionLibraryUiTest#totalsRequireTwoSourcesAndProxyRetryIsSeparate
  io.weave.client.ui.SubscriptionLibraryUiTest#quotaTextAndAccessibilityFollowChangedBytes
  io.weave.client.ui.SubscriptionLibraryUiTest#cachedCalendarDateFollowsLocaleAndSurvivesAnExpiryStateChange
  io.weave.client.data.LocalNetworkEvidenceStoreTest#renamingDoesNotChangeAuthorityOrReviveExpiredOrRevokedGrants
  io.weave.client.data.LocalNetworkEvidenceStoreTest#malformedIpModeRecoversWithoutTurningOnAppBypass
  io.weave.client.data.LocalNetworkEvidenceStoreTest#malformedStoredGrantRestrictionsCannotBecomeAutomatic
  io.weave.client.ui.LocalNetworkEvidenceUiTest#showsSavedModeApartFromInstalledAndDropsMissingIpcEvidence
  io.weave.client.ui.LocalNetworkEvidenceUiTest#coreVersionIsExplicitAndRetiredOperationsDoNotPublish
  io.weave.client.ui.NetworkRecordsUiTest#histogramScrollsToTheMinuteOfTheSelectedBin
  io.weave.client.ui.NetworkRecordsUiTest#histogramOffersTimeJumpsOnOneAccessibleNode
  io.weave.client.ui.NetworkRecordsUiTest#neutralRecordsKeepTheOriginalFailureFiltersAndAccessibleCounts
  io.weave.client.ui.NetworkRecordsUiTest#recordingIsOffUntilStartedAndStopForgetsRows
  io.weave.client.ui.NetworkRecordsUiTest#rtlHistogramHasOldestIntervalOnRight
  io.weave.client.ui.NetworkRecordsUiTest#dnsAndRuleTabsShowTheirRows
  io.weave.client.ui.NetworkRecordsUiTest#closedRequestShowsMeasuredBytesDurationAndSetupTime
  io.weave.client.ui.NetworkRecordsUiTest#requestAndDnsSheetsKeepRuleSeedsAndNeverRunACheckOnOpen
  io.weave.client.ui.NetworkRecordsUiTest#aFailedRequestOpensTheCheckWithItsAddress
  io.weave.client.ui.NetworkRecordsUiTest#invalidAddressCannotBeChecked
  io.weave.client.ui.NetworkRecordsUiTest#reportPreviewHasNoHostNames
  io.weave.client.ui.NetworkRecordsUiTest#disconnectingRemovesEveryRow
  io.weave.client.ui.MeasureUiTest#everyToolStopsThenCompletesWithTheChosenParameters
  io.weave.client.ui.MeasureUiTest#nothingIsAvailableWithoutAConnection
  io.weave.client.ui.MeasureUiTest#allSevenCardsOpenTheMatchingToolWithoutStartingAProbeAtLargeFontInRtl
  io.weave.client.ui.MeasureUiTest#uploadInProgressKeepsTheActualDownloadAndStopsOnTheFinalValue
  io.weave.client.ui.MeasureUiTest#comparisonRunsOnlyAfterATapAndRanksLines
  io.weave.client.ui.MeasureUiTest#leavingARunningMeasurementCancelsIt
  io.weave.client.ui.MeasureUiTest#loadingANodeKeepsTheOpenToolAcrossTheReconnect
  io.weave.client.ui.MeasureUiTest#ownSpeedServersReplaceTheDefaultOnes
  io.weave.client.ui.MeasureUiTest#ownStunServerIsTheOnlyOneContacted
  io.weave.client.ui.MeasureUiTest#certificateProblemsAreNamed
  io.weave.client.ui.MeasureUiTest#onlyAnEmptyTargetTakesTheKeyboardWhenParametersOpen
  io.weave.client.ui.MeasureUiTest#pathCanTargetANodeServer
  io.weave.client.ui.MeasureUiTest#meteredBatchRequiresConsentAndDividesTheLimit
  io.weave.client.ui.MeasureUiTest#entryMatrixContainsOnlyMeasuredTimesAndGaps
  io.weave.client.ui.MeasureUiTest#shareWaitsForConsentAndExplainsLossyExports
  io.weave.client.ui.MeasureRunLifecycleAndroidTest#cancelledScopeCannotLeaveTheRunForeverBusy
  io.weave.client.ui.MeasureRunLifecycleAndroidTest#cancelBeforeFirstDispatchClearsRunningWithoutExecutingTheProbe
  io.weave.client.ui.MeasureRunLifecycleAndroidTest#retiredRunCannotOverwriteTheNewerRetainedDraft
  io.weave.client.ui.MeasureRunLifecycleAndroidTest#ordinarySuccessFailureAndSecondStartRetainTheirContracts
  io.weave.client.core.diagnostics.NetworkRecordsParsingTest#parsesRowsAndKeepsUnknownReasonsVisible
  io.weave.client.core.diagnostics.NetworkRecordsParsingTest#ruleUsageParses
  io.weave.client.core.diagnostics.NetworkRecordsParsingTest#diagnosisParses
  io.weave.client.core.diagnostics.NetworkRecordsParsingTest#malformedMatchingFlowCannotProveProxy
  io.weave.client.core.diagnostics.LineMeasurementParsingTest#latencyAndSpeedParse
  io.weave.client.core.diagnostics.LineMeasurementParsingTest#udpParses
  io.weave.client.core.diagnostics.LineMeasurementParsingTest#tlsParsesAndKeepsUnknownProblems
  io.weave.client.core.diagnostics.LineMeasurementParsingTest#pathParses
  io.weave.client.ui.ControlToolsUiTest#dailySuccessRatesAreReadInOrderWithGaps
  io.weave.client.ui.ControlToolsUiTest#dailyCellsAlignForWholeFractionalAndSparseRatesAtLargeFont
  io.weave.client.ui.ControlToolsUiTest#aLimitIsChosenSavedAppliedAndRemoved
  io.weave.client.ui.ControlToolsUiTest#systemAppsAreRefusedAndLimitsThatDoNotApplyAreCalledOut
  io.weave.client.ui.ControlToolsUiTest#backgroundBlockingNeedsUsageAccessAndTurnsOnOnceItIsGranted
  io.weave.client.ui.ControlToolsUiTest#withdrawnUsageAccessIsShownUntilItIsBack
  io.weave.client.ui.ControlToolsUiTest#usageIsShownAndAnUnreadableFileCanBeCleared
  io.weave.client.ui.ControlToolsUiTest#applicationRowReadsEveryEnabledRestrictionAndOpensTheEditor
  io.weave.client.ui.ControlToolsUiTest#anUnreadableFileIsNotShownAsNoLimits
  io.weave.client.ui.ControlToolsUiTest#theReportAsksForHistoryThenComparesNodes
  io.weave.client.ui.ControlToolsUiTest#captureNeedsAnAppAndItsFileCanBeDeleted
  io.weave.client.ui.ControlToolsUiTest#aFinishedFileStaysReachableWithoutAConnection
  io.weave.client.core.control.AppControlStoreTest#limitsAlertsAndUsageAreStoredApart
  io.weave.client.core.control.AppControlStoreTest#creatingTheLimitsNeverWaitsForTheProfileLock
  io.weave.client.core.control.AppControlStoreTest#oneDamagedRowKeepsTheOthersAndBlocksItsApp
  io.weave.client.core.control.AppControlStoreTest#coreStatusIsParsedAndCrossesProcesses
  io.weave.client.core.control.AppControlStoreTest#captureStatusNamesWhyItEnded
  io.weave.client.core.control.AppControlStoreTest#remindersUseTheirOwnChannelAndARecoveredNodeIsWithdrawn
  io.weave.client.core.diagnostics.CoreApiParseTest#leavesDestinationEmptyWhenOnlyThePortIsKnown
  io.weave.client.core.diagnostics.CoreApiParseTest#ignoresDuplicateIdsAndNullFieldsWithoutLosingValidNumericPort
  io.weave.client.core.diagnostics.CoreApiParseTest#parsesTheControllerConnectionTable
  io.weave.client.core.diagnostics.CoreApiParseTest#reportsTruncationWithoutParsingPastTheDisplayedLimit
  io.weave.client.core.diagnostics.CoreApiParseTest#controllerInvalidCounterIsMissingNotANewBaseline
  io.weave.client.core.diagnostics.CoreApiParseTest#appCloseSnapshotRejectsConflictingDuplicateIdsButKeepsExactPositiveDuplicates
  io.weave.client.core.diagnostics.CoreApiParseTest#destructiveOwnerUidNeverCoercesTextFractionOrOutOfRangeNumber
  io.weave.client.core.diagnostics.CoreApiParseTest#fakeOwnerCacheCannotBypassCurrentFrameEligibility
  io.weave.client.core.vpn.Android197NativeBenchmarkTest#frameworkSnapshotsAndActualPackageResolution
  io.weave.client.ui.CustomGroupLargeSearchUiTest#overlongFilterPasteCannotEnableSavingTheTruncatedPrefix
  io.weave.client.ui.LibraryToolsUiTest#refreshedCatalogKeepsCurrentComparisonSelection
  io.weave.client.ui.LibraryToolsUiTest#pendingCatalogRetainsComparisonIntentWithoutResurrectingCancelledSelection
  io.weave.client.ui.RuleSetSaveFailureTest#oldSaveCannotCloseReopenedEditorForTheSameSet
  io.weave.client.DeviceLockPreferenceIntegrationTest#storedTimeoutRejectsWrongTypeAndUnsupportedValues
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#failedDiagnosticDraftCanRetryWithoutPublishingOrOpeningPicker
  io.weave.client.ui.AutomationDiagnosticsIntegrationTest#malformedEncryptedTrustPinCannotGrantWifiOrHotspotScope
  io.weave.client.core.diagnostics.NetworkRecordsParsingTest#unknownDnsSourceNeverInventsUpstreamTimingOrTransportEvidence
  io.weave.client.ui.DiagnosticSummaryUiTest#safeSummaryPreviewExplainsLocalEvidenceWithoutPrivateDetails
  io.weave.client.ui.SubscriptionDetailScrollTest#subscriptionDetailShowsSavedUpdateTimeAndUnknownWhenAbsent
  io.weave.client.ui.LibraryToolsUiTest#liveConnectionsFilterSeparatesMeasuredZeroFromMissingCounters
  io.weave.client.ui.RouteLensResultOwnershipTest#offlineRouteExplanationExportsTypedSafeReceiptPreviewWithoutNetworkOrPicker
  io.weave.client.ui.NetworkRecordsUiTest#dnsRecordingCanSeparateRemoteLocalAndUnknownWithoutChangingOtherTabs
  io.weave.client.ui.LibraryToolsUiTest#trafficCalendarExportsOnlySelectedMeasuredDayWithoutOpeningPicker
  io.weave.client.ui.RuleSetSaveFailureTest#signedRuleCardShowsStoredActiveVersionAndItsOwnExpiryAfterRestore
  io.weave.client.ui.LinkHistoryUiTest#adjacentWifiMobileSummaryNeverBridgesAnUncertainDefaultNetwork
  io.weave.client.ui.ControlToolsUiTest#remainingQuotaIsShownOnlyWithAnObservedCurrentBaseline
  io.weave.client.ui.SubscriptionDetailScrollTest#selectedSourceCadenceShowsEligibilityWithoutPromisingADispatch
)
if [[ $(printf '%s\n' "${quality_cases[@]}" | LC_ALL=C sort -u | awk 'END { print NR }') != "${#quality_cases[@]}" ]]; then
  echo "Android regression case names must be unique." >&2
  exit 1
fi
quality_filter=$(IFS=,; printf '%s' "${quality_cases[*]}")
settings_capture_run=hosted
"${target[@]}" shell run-as "$product_id" rm -f cache/weave-b197-native-performance.txt
"${target[@]}" shell am instrument -w -r ${slow_timing[@]+"${slow_timing[@]}"} -e isolatedLocalHistoryTest true -e captureUi true -e weaveQaRun "$settings_capture_run" -e class "$quality_filter" \
  "$component" > "$results/quality-regressions.txt" 2>&1
grep -Fx "OK (${#quality_cases[@]} tests)" "$results/quality-regressions.txt" || {
  show_instrumentation_failures "$results/quality-regressions.txt"
  exit 1
}
awk -v expected="$quality_filter" '
  BEGIN { count = split(expected, cases, ","); for (i = 1; i <= count; i++) named[cases[i]] = 1 }
  { sub(/\r$/, "") }
  /^INSTRUMENTATION_STATUS: class=/ { cls = substr($0, index($0, "=") + 1) }
  /^INSTRUMENTATION_STATUS: test=/ { method = substr($0, index($0, "=") + 1) }
  /^INSTRUMENTATION_STATUS_CODE:/ {
    id = cls "#" method
    if (!(id in named)) bad++
    else if ($2 == 1) starts[id]++
    else if ($2 == 0) passes[id]++
    else bad++
    cls = method = ""
  }
  END {
    for (id in named) if (starts[id] != 1 || passes[id] != 1) bad++
    exit (bad != 0)
  }
' "$results/quality-regressions.txt"

# Fresh native benchmark artifact from the named instrumentation method, no shared device data.
"${target[@]}" exec-out run-as "$product_id" cat cache/weave-b197-native-performance.txt > "$results/b197-native-performance.txt"
python3 tools/read-android-b197-benchmarks.py --native "$results/b197-native-performance.txt"

# These files are generated by the real screen with synthetic settings only.
for screen in settings settings-about settings-dark settings-search settings-category-dark; do
  "${target[@]}" pull "/sdcard/Android/data/$product_id/files/qa/settings/$settings_capture_run/$screen.png"     "$results/$screen.png"
  test -s "$results/$screen.png"
done

"${target[@]}" pull "/sdcard/Android/data/$product_id/files/qa/rc108/after-connection-actions.png" "$results/connection-actions.png"
test -s "$results/connection-actions.png"

"${target[@]}" exec-out run-as "$product_id" cat cache/weave-local-link-history.png > "$results/link-history.png"
test -s "$results/link-history.png"

for screen in ux10-route-search ux10-subscription-search; do
  "${target[@]}" exec-out run-as "$product_id" cat "cache/$screen.png" > "$results/$screen.png"
  test -s "$results/$screen.png"
done

# The network tools against the real core and TUN, with a local proxy and no real destination.
# Granting the VPN app-op replaces the system consent dialog on this disposable guest only.
vpn_classes=io.weave.client.core.engine.NetworkRecordsVpnTest,io.weave.client.core.engine.MeasureVpnTest,io.weave.client.core.engine.AppControlVpnTest,io.weave.client.core.hotspot.HotspotShareDeviceTest
vpn_args=(-e isolatedVpnTest true -e class "$vpn_classes")
# An earlier run's backup picker leaves airplane mode on. The hotspot takes over Wi-Fi, so a reload needs mobile data.
"${target[@]}" shell cmd connectivity airplane-mode disable
# External host-owned guest and actual paired APK identities were verified before installation.
original_activate_mode=$(read_external_appop_mode ACTIVATE_VPN)
original_install_mode=$(read_external_appop_mode REQUEST_INSTALL_PACKAGES)
if [[ $original_activate_mode != allow ]]; then
  vpn_fixture_restore_activate=1
  "${target[@]}" shell cmd appops set "$product_id" ACTIVATE_VPN allow
fi
[[ $(read_external_appop_mode ACTIVATE_VPN) == allow ]]
if [[ $original_install_mode != allow ]]; then
  vpn_fixture_restore_install=1
  "${target[@]}" shell cmd appops set "$product_id" REQUEST_INSTALL_PACKAGES allow
fi
[[ $(read_external_appop_mode REQUEST_INSTALL_PACKAGES) == allow ]]
"${target[@]}" shell am instrument -w -r "${vpn_args[@]}" ${slow_timing[@]+"${slow_timing[@]}"} "$component" > "$results/vpn-instrumentation.txt" 2>&1
# am instrument -w has returned and delivered its final status. Permission
# restoration can kill the app UID, so it must happen outside that child.
restore_external_vpn_fixture
# Require every exact VPN method in the same pinned phase roster, not only
# a favorable test count: an assumption can otherwise still print OK.
awk '
  { sub(/\r$/, "") }
  NR == FNR {
    if ($0 ~ /^vpn\|/) {
      id = substr($0, 5)
      if (id !~ /^[A-Za-z0-9_.$]+#[A-Za-z0-9_$]+$/ || id in expected) bad++
      else { expected[id] = 1; wanted++ }
    }
    next
  }
  /^INSTRUMENTATION_STATUS: class=/ {
    if (cls != "") bad++
    cls = substr($0, 31)
    next
  }
  /^INSTRUMENTATION_STATUS: test=/ {
    if (name != "") bad++
    name = substr($0, 30)
    next
  }
  /^INSTRUMENTATION_STATUS_CODE:/ {
    id = cls "#" name
    code = $0; sub(/^INSTRUMENTATION_STATUS_CODE:[[:space:]]*/, "", code)
    if (!(id in expected) || cls == "" || name == "") bad++
    else if (code == "1") {
      if (++starts[id] != 1) bad++
      started++
    } else if (code == "0") {
      if (starts[id] != 1 || ++passes[id] != 1) bad++
      passed++
    } else bad++
    cls = name = ""
    next
  }
  $0 == "OK (" wanted (wanted == 1 ? " test)" : " tests)") { summary++ }
  /^INSTRUMENTATION_(FAILED|ABORTED)/ { bad++ }
  /^INSTRUMENTATION_CODE:/ { if ($0 == "INSTRUMENTATION_CODE: -1") final++; else bad++ }
  END {
    for (id in expected) if (starts[id] != 1 || passes[id] != 1) bad++
    if (cls != "" || name != "" || wanted == 0 || summary != 1 || final != 1 || started != wanted || passed != wanted) bad++
    printf "VPN network tools: %d expected, %d started, %d passed, %d exact-roster errors\n", wanted, started, passed, bad
    exit (bad != 0)
  }
' "$root/tools/android-arm-full-phase-roster.txt" "$results/vpn-instrumentation.txt" || {
  show_instrumentation_failures "$results/vpn-instrumentation.txt"
  exit 1
}

# Run the namespace-isolated provider picker case last; the outer job discards its guest.
WEAVE_TEST_RESULTS="$results" bash "$root/tools/test-android-backup-picker.sh" "$serial"
