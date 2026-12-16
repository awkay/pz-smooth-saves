package com.fulcrologic.smoothsaves.core;

/** Every {@link MetaEngineTest} test again with positional writes ({@link ChannelSaveFile}) instead of a mapping. */
class MetaEnginePositionalTest extends MetaEngineTest {
    @Override
    SaveFile.Factory files() {
        return SaveFile.POSITIONAL;
    }

    @Override
    long p99BudgetNanos() {
        return 20_000_000L;
    }
}
