package com.bablsoft.accessflow.netzone.internal;

import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.framework.AbstractAdvisingBeanPostProcessor;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.ObjectProvider;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Adds {@link NetworkZoneGuard} in front of the services listed in {@link NetworkZoneRules}, without touching their
 * code. The guard bean is looked up on first call and kept, so registering this post-processor never forces
 * the core services to be created before they are proxied for transactions.
 */
class NetworkZoneAdvisingPostProcessor extends AbstractAdvisingBeanPostProcessor {

    static final List<Class<?>> GUARDED = NetworkZoneRules.guarded();

    NetworkZoneAdvisingPostProcessor(ObjectProvider<NetworkZoneGuard> guard) {
        var resolved = new AtomicReference<NetworkZoneGuard>();
        MethodInterceptor lazyGuard = invocation -> {
            var current = resolved.get();
            if (current == null) {
                current = guard.getObject();
                resolved.compareAndSet(null, current);
            }
            return current.invoke(invocation);
        };
        this.advisor = new DefaultPointcutAdvisor(new GuardedMethods(), lazyGuard);
        this.beforeExistingAdvisors = true;
    }

    /** Methods declared on one of the {@link #GUARDED} interfaces, on any class implementing it. */
    static final class GuardedMethods extends StaticMethodMatcherPointcut {

        @Override
        public boolean matches(Method method, Class<?> targetClass) {
            for (var type : GUARDED) {
                if (type.isAssignableFrom(targetClass) && declares(type, method)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean declares(Class<?> type, Method method) {
            try {
                type.getMethod(method.getName(), method.getParameterTypes());
                return true;
            } catch (NoSuchMethodException ex) {
                return false;
            }
        }
    }
}
