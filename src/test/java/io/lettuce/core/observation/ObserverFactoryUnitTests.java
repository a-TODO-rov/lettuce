/*
 * Copyright 2011-Present, Redis Ltd. and Contributors
 * All rights reserved.
 *
 * Licensed under the MIT License.
 */
package io.lettuce.core.observation;

import static io.lettuce.TestTags.UNIT_TEST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.lettuce.core.resource.ClientResources;

/**
 * Unit tests for {@link ObserverFactory}.
 */
@Tag(UNIT_TEST)
class ObserverFactoryUnitTests {

    @Test
    void shouldReturnTheSameObserversForTheSameResources() {

        ClientResources resources = mock(ClientResources.class);

        assertThat(ObserverFactory.getObservers(resources)).isSameAs(ObserverFactory.getObservers(resources));
    }

    @Test
    void shouldHaveNoObserversWhileNoConsumerIsEnabled() {
        assertThat(ObserverFactory.getObservers(mock(ClientResources.class))).isEmpty();
    }

}
