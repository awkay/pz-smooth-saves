package com.fulcrologic.smoothsaves.core;

/** Every {@link ZoneEngineTest} test again with positional writes ({@link ChannelSaveFile}) instead of a mapping. */
class ZoneEnginePositionalTest extends ZoneEngineTest {
    @Override
    SaveFile.Factory files() {
        return SaveFile.POSITIONAL;
    }

    @Override
    long p99BudgetNanos() {
        return 20_000_000L;
    }
}
