use androiddesktop_pairing_core::{PairingGuard, PairingGuardDecision};

#[test]
fn fifth_attempt_can_succeed_without_poisoning_the_next_attempt() {
    let mut guard = PairingGuard::default();

    for attempt in 0..4_u64 {
        let now = attempt * 1_000;
        assert_eq!(guard.begin_attempt(now), PairingGuardDecision::Allowed);
        assert_eq!(
            guard.register_failure(now + 10),
            PairingGuardDecision::Rejected
        );
    }

    assert_eq!(guard.begin_attempt(4_000), PairingGuardDecision::Allowed);
    guard.register_success();

    assert_eq!(guard.begin_attempt(5_000), PairingGuardDecision::Allowed);
    assert_eq!(
        guard.register_failure(5_010),
        PairingGuardDecision::Rejected
    );
}

#[test]
fn in_flight_success_can_clear_a_lock_triggered_by_another_attempt() {
    let mut guard = PairingGuard::default();

    for attempt in 0..4_u64 {
        let now = attempt * 1_000;
        assert_eq!(guard.begin_attempt(now), PairingGuardDecision::Allowed);
        assert_eq!(
            guard.register_failure(now + 10),
            PairingGuardDecision::Rejected
        );
    }

    // Two attempts may already be in flight at the same time.
    assert_eq!(guard.begin_attempt(4_000), PairingGuardDecision::Allowed);
    assert!(matches!(
        guard.begin_attempt(4_001),
        PairingGuardDecision::Locked {
            newly_locked: true,
            ..
        }
    ));

    // The earlier in-flight attempt can still complete successfully, matching the
    // old Kotlin behavior that cleared failure and lock state after pairingStore.pair().
    guard.register_success();
    assert_eq!(guard.begin_attempt(4_100), PairingGuardDecision::Allowed);
}
