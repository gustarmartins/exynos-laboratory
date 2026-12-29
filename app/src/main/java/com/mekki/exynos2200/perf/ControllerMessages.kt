package com.mekki.exynos2200.perf

import com.mekki.exynos2200.R
import com.mekki.exynos2200.appString

// Modules send English messages instead of ids, so these keys are part of the wire format.
internal fun controllerMessage(raw: String): String {
    val key = raw.trim()
    val id = when (key) {
        "Check the module in your root manager." -> R.string.ctl_check_the_module_in_your_root_manager
        "Root is required." -> R.string.ctl_root_is_required
        "The module lock is unreadable. No setting was changed." -> R.string.ctl_the_module_lock_is_unreadable_no_setting_was
        "Unsupported module layout." -> R.string.ctl_unsupported_module_layout
        "An activation is already running." -> R.string.ctl_an_activation_is_already_running
        "Stage the bundled module with Flash before activating." -> R.string.ctl_stage_the_bundled_module_with_flash_before_activating
        "Missing module files." -> R.string.ctl_missing_module_files
        "The staged files differ from this app. Flash its bundled module first." -> R.string.ctl_the_staged_files_differ_from_this_app_flash
        "Could not preserve module labels." -> R.string.ctl_could_not_preserve_module_labels
        "The prepared runtime failed verification." -> R.string.ctl_the_prepared_runtime_failed_verification
        "Thermal controls are busy. Try again." -> R.string.ctl_thermal_controls_are_busy_try_again
        "Clock controls are busy. Try again." -> R.string.ctl_clock_controls_are_busy_try_again
        "The staged update changed during activation." -> R.string.ctl_the_staged_update_changed_during_activation
        "Wait for the thermal pause to finish or tap Stop first." -> R.string.ctl_wait_for_the_thermal_pause_to_finish_or
        "Unsupported active module layout." -> R.string.ctl_unsupported_active_module_layout
        "The installed module uses mounts." -> R.string.ctl_the_installed_module_uses_mounts
        "A controller request is pending. Try again after it finishes." -> R.string.ctl_a_controller_request_is_pending_try_again_after
        "The filesystem could not switch module versions." -> R.string.ctl_the_filesystem_could_not_switch_module_versions
        "Rollback failed. Check the module in your root manager." -> R.string.ctl_rollback_failed_check_the_module_in_your_root
        "Verification failed. Restored the prior runtime." -> R.string.ctl_verification_failed_restored_the_prior_runtime
        "Module files updated. Check the thermal watchdog before retrying." -> R.string.ctl_module_files_updated_check_the_thermal_watchdog_before
        "Files updated. Could not hand off the worker. Retry activation." -> R.string.ctl_files_updated_could_not_hand_off_the_worker
        "Worker handoff could not be verified." -> R.string.ctl_worker_handoff_could_not_be_verified
        "Rule saved; the battery clock worker could not be started. Reconnect to retry." -> R.string.ctl_rule_saved_the_battery_clock_worker_could_not
        "Battery clock rule saved; worker confirmation is pending." -> R.string.ctl_battery_clock_rule_saved_worker_confirmation_is_pending
        "Override released; newer system settings preserved." -> R.string.ctl_override_released_newer_system_settings_preserved
        "Display request released; newer system selection preserved." -> R.string.ctl_display_request_released_newer_system_selection_preserved
        "Previous frequency worker returned an invalid cleanup proof. No new request was dispatched." -> R.string.ctl_previous_frequency_worker_returned_an_invalid_cleanup_proof
        "Previous GPU worker withdrawal is unverified. No shared request was dispatched." -> R.string.ctl_previous_gpu_worker_withdrawal_is_unverified_no_shared
        "Previous frequency worker is unverified. No new request was dispatched." -> R.string.ctl_previous_frequency_worker_is_unverified_no_new_request
        "The prior resource request is unverified. Use Off and review its result." -> R.string.ctl_the_prior_resource_request_is_unverified_use_off
        "Frequency request is off; no resource was dispatched." -> R.string.ctl_frequency_request_is_off_no_resource_was_dispatched
        "Owned frequency request verified." -> R.string.ctl_owned_frequency_request_verified
        "Owned frequency request withdrawn." -> R.string.ctl_owned_frequency_request_withdrawn
        "Priority selection saved; its effect is paused by battery clocks." -> R.string.ctl_priority_selection_saved_its_effect_is_paused_by
        "A newer resource request replaced this edit." -> R.string.ctl_a_newer_resource_request_replaced_this_edit
        "The exact frequency request was refused." -> R.string.ctl_the_exact_frequency_request_was_refused
        "Frequency ownership or effect could not be verified." -> R.string.ctl_frequency_ownership_or_effect_could_not_be_verified
        "Device restarted before request verification." -> R.string.ctl_device_restarted_before_request_verification
        "Frequency worker stopped before request verification." -> R.string.ctl_frequency_worker_stopped_before_request_verification
        "Frequency worker receipt could not be reconciled." -> R.string.ctl_frequency_worker_receipt_could_not_be_reconciled
        "Could not start CPU/GPU recovery. Check priority settings and retry." -> R.string.ctl_could_not_start_cpu_gpu_recovery_check_priority
        "Samsung clock controls were unavailable. Use Recover priority workers to retry." -> R.string.ctl_samsung_clock_controls_were_unavailable_use_recover_priority
        "Device restarted during priority recovery. Review current settings." -> R.string.ctl_device_restarted_during_priority_recovery_review_current_settings
        "Samsung took too long to list the old clock requests. No replacement worker was started." -> R.string.ctl_samsung_took_too_long_to_list_the_old
        "Priority recovery timed out before all clock settings could be confirmed." -> R.string.ctl_priority_recovery_timed_out_before_all_clock_settings
        "Newer performance settings were preserved. Review before recovering." -> R.string.ctl_newer_performance_settings_were_preserved_review_before_recovering
        "Previous priority requests could not be verified absent." -> R.string.ctl_previous_priority_requests_could_not_be_verified_absent
        "Newer priority settings were preserved." -> R.string.ctl_newer_priority_settings_were_preserved
        "Newer battery clock settings were preserved." -> R.string.ctl_newer_battery_clock_settings_were_preserved
        "A restored priority request could not be verified. Review its result." -> R.string.ctl_a_restored_priority_request_could_not_be_verified
        "Priority controls recovered with saved settings preserved." -> R.string.ctl_priority_controls_recovered_with_saved_settings_preserved
        "Previous GPU session is unverified. No new worker was started." -> R.string.ctl_previous_gpu_session_is_unverified_no_new_worker
        "GPU session is off." -> R.string.ctl_gpu_session_is_off
        "Off was saved; the previous worker could not verify withdrawal." -> R.string.ctl_off_was_saved_the_previous_worker_could_not
        "GPU worker receipt could not be reconciled." -> R.string.ctl_gpu_worker_receipt_could_not_be_reconciled
        "Owned GPU request verified." -> R.string.ctl_owned_gpu_request_verified
        "Owned GPU request withdrawn." -> R.string.ctl_owned_gpu_request_withdrawn
        "A newer GPU request replaced this edit." -> R.string.ctl_a_newer_gpu_request_replaced_this_edit
        "The exact GPU request was refused." -> R.string.ctl_the_exact_gpu_request_was_refused
        "GPU ownership or effect could not be verified." -> R.string.ctl_gpu_ownership_or_effect_could_not_be_verified
        "GPU worker stopped before request verification." -> R.string.ctl_gpu_worker_stopped_before_request_verification
        "Could not save the hardware journal; this write was not attempted." -> R.string.ctl_could_not_save_the_hardware_journal_this_write
        "CPU policy membership changed during restoration. Review the partial result." -> R.string.ctl_cpu_policy_membership_changed_during_restoration_review_the
        "Live values changed, but the saved CPU policy could not be recorded." -> R.string.ctl_live_values_changed_but_the_saved_cpu_policy
        "Could not hold the selected cluster clock ceiling." -> R.string.ctl_could_not_hold_the_selected_cluster_clock_ceiling
        "Cluster ceiling applied and verified." -> R.string.ctl_cluster_ceiling_applied_and_verified
        "Clock limit removed." -> R.string.ctl_clock_limit_removed
        "GPU controls changed before any hardware write. Refresh and review." -> R.string.ctl_gpu_controls_changed_before_any_hardware_write_refresh
        "Live values changed, but the saved GPU policy could not be recorded." -> R.string.ctl_live_values_changed_but_the_saved_gpu_policy
        "Root access is required." -> R.string.ctl_root_access_is_required
        "Priority recovery could not be verified. Review current settings." -> R.string.ctl_priority_recovery_could_not_be_verified_review_current
        "Interrupted operation. Observations refreshed; effects were not repeated." -> R.string.ctl_interrupted_operation_observations_refreshed_effects_were_not_repeated
        "Request ID collision." -> R.string.ctl_request_id_collision
        "Device restarted. Refresh and review the control." -> R.string.ctl_device_restarted_refresh_and_review_the_control
        "Controller state changed. Refresh and retry." -> R.string.ctl_controller_state_changed_refresh_and_retry
        "Unsupported operation or changed prior value. Refresh and review the control." -> R.string.ctl_unsupported_operation_or_changed_prior_value_refresh_and
        "Requested CPU-policy readback is unavailable." -> R.string.ctl_requested_cpu_policy_readback_is_unavailable
        "Priority recovery could not be verified." -> R.string.ctl_priority_recovery_could_not_be_verified
        "Clock request accepted; exact requested-value readback is unavailable. Effective clocks may differ." -> R.string.ctl_clock_request_accepted_exact_requested_value_readback_is
        "Requested values verified." -> R.string.ctl_requested_values_verified
        "Some values were refused or changed. Review readback before retrying." -> R.string.ctl_some_values_were_refused_or_changed_review_readback
        "Boot profile already claimed; no replay." -> R.string.ctl_boot_profile_already_claimed_no_replay
        "Thermal controller busy" -> R.string.ctl_thermal_controller_busy
        "Thermal apply incomplete; restoring" -> R.string.ctl_thermal_apply_incomplete_restoring
        "Could not clear previous thermal pause or warning." -> R.string.ctl_could_not_clear_previous_thermal_pause_or_warning
        "Could not reset the charging guard before starting thermal bypass." -> R.string.ctl_could_not_reset_the_charging_guard_before_starting
        "Could not clear the previous thermal stop record." -> R.string.ctl_could_not_clear_the_previous_thermal_stop_record
        "Could not launch the thermal watchdog process." -> R.string.ctl_could_not_launch_the_thermal_watchdog_process
        "Thermal watchdog timed out before becoming ready." -> R.string.ctl_thermal_watchdog_timed_out_before_becoming_ready
        "Thermal watchdog exited before becoming ready." -> R.string.ctl_thermal_watchdog_exited_before_becoming_ready
        "Thermal watchdog exited right after starting." -> R.string.ctl_thermal_watchdog_exited_right_after_starting
        "Watchdog could not enter the root cgroup." -> R.string.ctl_watchdog_could_not_enter_the_root_cgroup
        "Watchdog could not read its process start time." -> R.string.ctl_watchdog_could_not_read_its_process_start_time
        "Watchdog could not write its ready marker." -> R.string.ctl_watchdog_could_not_write_its_ready_marker
        "Could not save thermal bypass state." -> R.string.ctl_could_not_save_thermal_bypass_state
        "This thermal warning has expired." -> R.string.ctl_this_thermal_warning_has_expired
        "Controller is busy. Try again." -> R.string.ctl_controller_is_busy_try_again
        "Governor write was rejected." -> R.string.ctl_governor_write_was_rejected
        "Governor request was rejected." -> R.string.ctl_governor_request_was_rejected
        "Governor readback changed after the request." -> R.string.ctl_governor_readback_changed_after_the_request
        "Governor readback is unavailable; the request is unverified." -> R.string.ctl_governor_readback_is_unavailable_the_request_is_unverified
        "Minimum frequency write was rejected." -> R.string.ctl_minimum_frequency_write_was_rejected
        "Minimum frequency request was rejected." -> R.string.ctl_minimum_frequency_request_was_rejected
        "Minimum frequency readback changed after the request." -> R.string.ctl_minimum_frequency_readback_changed_after_the_request
        "Minimum frequency readback is unavailable; the request is unverified." -> R.string.ctl_minimum_frequency_readback_is_unavailable_the_request_is
        "Maximum frequency write was rejected." -> R.string.ctl_maximum_frequency_write_was_rejected
        "Maximum frequency request was rejected." -> R.string.ctl_maximum_frequency_request_was_rejected
        "Maximum frequency readback changed after the request." -> R.string.ctl_maximum_frequency_readback_changed_after_the_request
        "Maximum frequency readback is unavailable; the request is unverified." -> R.string.ctl_maximum_frequency_readback_is_unavailable_the_request_is
        "Control write was rejected." -> R.string.ctl_control_write_was_rejected
        "Control request was rejected." -> R.string.ctl_control_request_was_rejected
        "Control readback changed after the request." -> R.string.ctl_control_readback_changed_after_the_request
        "Control readback is unavailable; the request is unverified." -> R.string.ctl_control_readback_is_unavailable_the_request_is_unverified
        else -> return key // Device-specific diagnostics and messages from other versions.
    }
    return appString(id)
}
