package cn.paperfly.workbench;

/** Session-only selection for one pair. Switching pairs never inherits a previous opt-in. */
enum PairSync {
    OFF(false, false), SCROLL(true, false), TAP(false, true), BOTH(true, true);

    final boolean scroll, tap;

    PairSync(boolean scroll, boolean tap) {
        this.scroll = scroll;
        this.tap = tap;
    }

    PairSync toggle(PairSync action) {
        if (action == TAP) return scroll ? (tap ? SCROLL : BOTH) : (tap ? OFF : TAP);
        if (action == SCROLL) return tap ? (scroll ? TAP : BOTH) : (scroll ? OFF : SCROLL);
        throw new IllegalArgumentException("Expected one gesture");
    }
}
