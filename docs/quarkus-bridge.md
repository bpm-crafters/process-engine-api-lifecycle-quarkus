# Quarkus lifecycle bridge

The bridge connects Quarkus startup and shutdown to the Process Engine API 1.8 lifecycle. It does not provide an engine adapter or task delivery.
Use it with any implementation that supplies the Process Engine API beans your application needs.

## Add the dependency

The bridge JAR requires Java 21. Add it as a normal Maven dependency in your Quarkus application. This example uses the snapshot version from
this repository's `pom.xml`.

```xml
<dependency>
  <groupId>dev.bpm-crafters.process-engine-api</groupId>
  <artifactId>process-engine-api-lifecycle-quarkus</artifactId>
  <version>2026.12.1-SNAPSHOT</version>
</dependency>
```

Quarkus Arc discovers the bridge's CDI beans from the dependency. No enable setting is required. At startup, the bridge uses CDI to resolve
an unqualified `TaskSubscriptionApi` bean you must provide.

The bridge provides a default `ProcessApplicationLifecycle` coordinator. To replace it, provide an unqualified `@Singleton` or
`@ApplicationScoped` bean of that type so the bridge and other injection points share the same coordinator.

## Observe the lifecycle

Use `jakarta.enterprise.event.Observes` on the event type from `dev.bpmcrafters.processengineapi.quarkus.lifecycle`.
The bridge starts the lifecycle after default-priority Quarkus startup observers and after `@Startup` beans that use the default priority.
On normal shutdown it stops the lifecycle before default-priority Quarkus shutdown observers.

With the default coordinator, the phases run in the order below. At each phase, the bridge fires its typed CDI event synchronously after the
participants it discovered for that phase. You do not need observer priority to run after those participants.

| Phase | CDI event | What to do or expect |
| --- | --- | --- |
| `INFRASTRUCTURE_READY` | `ProcessApplicationInfrastructureReadyEvent` | Process Engine API infrastructure is ready. |
| `SUBSCRIPTION_REGISTRATION` | `TaskSubscriptionRegistrationEvent` | Register task subscriptions and wait for registration to finish. |
| `SUBSCRIPTIONS_REGISTERED` | `TaskSubscriptionsRegisteredEvent` | The synchronous registration window has closed. |
| `RUNNING` | `ProcessApplicationRunningEvent` | Startup participants have run, including any that start task delivery in this phase. |
| `STOPPING` | `ProcessApplicationStoppingEvent` | Unsubscribe after same-phase participants have attempted to stop delivery. |
| `STOPPED` | `ProcessApplicationStoppedEvent` | The lifecycle reaches its final boundary before CDI disposes application beans. |

## Register and release a subscription

Use the bridge events, not raw Quarkus startup and shutdown events, to manage task subscriptions. Take the API from the registration event and
wait for `subscribeForTask` to finish before returning. Keep the API and the returned handle for shutdown; the stopping context does not expose
the subscription API.

This Java example uses Process Engine API 1.8 to register an external task handler that completes `create-greeting` tasks with an output variable.
It assumes your application supplies CDI beans for `TaskSubscriptionApi` and `ServiceTaskCompletionApi`. Inject the completion API into the
bean rather than the observer method because the handler can run after the observer returns.

```java
package org.acme;

import dev.bpmcrafters.processengineapi.quarkus.lifecycle.ProcessApplicationStoppingEvent;
import dev.bpmcrafters.processengineapi.quarkus.lifecycle.TaskSubscriptionRegistrationEvent;
import dev.bpmcrafters.processengineapi.task.CompleteTaskCmd;
import dev.bpmcrafters.processengineapi.task.ServiceTaskCompletionApi;
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd;
import dev.bpmcrafters.processengineapi.task.TaskInformation;
import dev.bpmcrafters.processengineapi.task.TaskSubscription;
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi;
import dev.bpmcrafters.processengineapi.task.TaskType;
import dev.bpmcrafters.processengineapi.task.UnsubscribeFromTaskCmd;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.util.Map;
import java.util.Set;

@ApplicationScoped
public class GreetingSubscription {
  @Inject
  ServiceTaskCompletionApi completion;

  private TaskSubscriptionApi subscriptions;
  private TaskSubscription handle;

  void register(@Observes TaskSubscriptionRegistrationEvent event) {
    subscriptions = event.getContext().getTaskSubscriptionApi();
    handle = subscriptions.subscribeForTask(new SubscribeForTaskCmd(
        Map.of(), TaskType.EXTERNAL, "create-greeting", Set.of(),
        (task, variables) -> completion.completeTask(
            new CompleteTaskCmd(task.getTaskId(), Map.of("greeting", "Hello"))).join(),
        (TaskInformation task) -> {}
    )).join();
  }

  void stop(@Observes ProcessApplicationStoppingEvent event) {
    if (handle != null) {
      subscriptions.unsubscribe(new UnsubscribeFromTaskCmd(handle)).join();
      handle = null;
    }
  }
}
```

## Add lifecycle participants

For adapter hooks or custom phases, implement `ProcessApplicationLifecycleParticipant` in a CDI bean. Return the phase from `getPhase()` and
perform the work in `onPhase(context)`.