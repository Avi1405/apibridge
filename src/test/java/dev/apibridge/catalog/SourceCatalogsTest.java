package dev.apibridge.catalog;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SourceCatalogsTest {
    @ParameterizedTest
    @ValueSource(strings = {"orders", "inventory", "sandbox,sandbox", "order_sandbox", "sandbox,",
            "one,two,three,four,five,six,seven,eight"})
    void rejectsAmbiguousOrExcessSourceConfiguration(String sourceIds) {
        var contract = new FixtureContract(new ObjectMapper());

        assertThatThrownBy(() -> new SourceCatalogs(contract, sourceIds))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
