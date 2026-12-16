package com.bablsoft.accessflow.netzone.internal;

import com.bablsoft.accessflow.core.api.DatasourceAdminService;
import com.bablsoft.accessflow.core.api.QueryRequestLookupService;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.Advised;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NetworkZoneAdvisingPostProcessorTest {

    @Test
    void pointcutMatchesOnlyGuardedInterfaceMethods() throws Exception {
        var pointcut = new NetworkZoneAdvisingPostProcessor.GuardedMethods();

        assertThat(pointcut.matches(QueryRequestLookupService.class.getMethod("findById", UUID.class),
                QueryRequestLookupService.class)).isTrue();
        assertThat(pointcut.matches(Object.class.getMethod("toString"), QueryRequestLookupService.class)).isFalse();
        assertThat(pointcut.matches(Object.class.getMethod("toString"), String.class)).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void proxiesAGuardedBeanAndDelegatesToTheLazilyResolvedGuard() throws Throwable {
        var guard = mock(NetworkZoneGuard.class);
        when(guard.invoke(any(MethodInvocation.class))).thenReturn(Optional.empty());
        ObjectProvider<NetworkZoneGuard> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(guard);
        var processor = new NetworkZoneAdvisingPostProcessor(provider);
        processor.setBeanClassLoader(getClass().getClassLoader());
        var target = mock(QueryRequestLookupService.class);

        var proxied = (QueryRequestLookupService) processor.postProcessAfterInitialization(target, "lookup");

        assertThat(proxied).isInstanceOf(Advised.class);
        assertThat(proxied.findById(UUID.randomUUID())).isEmpty();
        verify(guard).invoke(any(MethodInvocation.class));

        var untouched = new Object();
        assertThat(processor.postProcessAfterInitialization(untouched, "other")).isSameAs(untouched);
        assertThat(NetworkZoneAdvisingPostProcessor.GUARDED).contains(DatasourceAdminService.class);
    }
}
