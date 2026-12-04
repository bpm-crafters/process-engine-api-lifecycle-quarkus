package dev.bpmcrafters.processengineapi.quarkus.lifecycle

import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleContext
import dev.bpmcrafters.processengineapi.lifecycle.TaskSubscriptionRegistrationContext

sealed interface ProcessEngineApiLifecycleEvent {
  val context: ProcessApplicationLifecycleContext
}

class ProcessApplicationInfrastructureReadyEvent(override val context: ProcessApplicationLifecycleContext) :
  ProcessEngineApiLifecycleEvent

/**
 * Register subscriptions synchronously with the API provided by [context].
 * Keep each handle and its API in a CDI lifecycle participant with a shared scope such as `@ApplicationScoped`
 * or `@Singleton`, so the observer and the `STOPPING` callback use the same bean instance.
 * `@Dependent` does not ensure that they share an instance.
 */
class TaskSubscriptionRegistrationEvent(override val context: TaskSubscriptionRegistrationContext) :
  ProcessEngineApiLifecycleEvent

class TaskSubscriptionsRegisteredEvent(override val context: ProcessApplicationLifecycleContext) :
  ProcessEngineApiLifecycleEvent

class ProcessApplicationRunningEvent(override val context: ProcessApplicationLifecycleContext) :
  ProcessEngineApiLifecycleEvent

/**
 * Shutdown notification fired after the bridge-discovered `STOPPING` participants.
 * A failing synchronous observer skips the remaining observers of this event, not other shutdown participants
 * of the default coordinator. Use separate lifecycle participants for subscription cleanup.
 */
class ProcessApplicationStoppingEvent(override val context: ProcessApplicationLifecycleContext) :
  ProcessEngineApiLifecycleEvent

class ProcessApplicationStoppedEvent(override val context: ProcessApplicationLifecycleContext) :
  ProcessEngineApiLifecycleEvent
