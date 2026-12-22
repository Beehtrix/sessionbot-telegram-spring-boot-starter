# Arguments of the app's own types: `ArgumentResolver` and `@Resolved`

Date: 2026-12-19 · Status: approved by the owner · Milestone 0.11.0 · Issue #170

## Intent

A command method can take `User`, `Update`, `UpdateWrapper`, `DynamicParameters`, `CommandContext` and the chat id,
but no type of the app's own. Most of family-iot's handlers start by turning the sender into its `Caller`:
`callers.current(from.getId())` appears 85 times, with the rest of each method nested in its `flatMap`. The app wants
to register a resolver for a type once and take that type as a parameter.

```java
@Component
class CallerArgument implements ArgumentResolver<Caller> {
    public Mono<Caller> resolve(CommandContext context) {
        return callers.current(context.getUser().getId());
    }
}

@OnCallback
public Mono<Screen> open(OpenSettings action, @Resolved Caller caller) {
    return lists.viewFor(caller, action.listId()).flatMap(list -> presenter.settings(caller, list));
}
```

## Decided by the owner

- **A marker on the parameter: `@Resolved`.** The type alone was rejected for two reasons.
  - A record type, which domain types often are, would read as a `ParameterRecord`, a set of answers. The library
    would have to tell the two apart by the beans in the context.
  - Without a resolver in the context, the bot would then silently ask the user for the record's components.
  - With the marker, the reader and the startup checks both know what the parameter is.
- **Resolved only when the method runs**, inside the invocation. A step that asks for an answer does not resolve.
- **Methods only.** The methods the library calls by reflection take it: `@OnCommand`, `@CommandFallback`,
  `@OnCallback` and the deprecated `@CommandMethod`, which share the code path.
  - The fixed-signature interfaces get no `context.get(Caller.class)` for now: the six bare handlers, `OptionsProvider`
    and the renderers. Such an accessor would still return a `Mono`, so the nesting stays, and the app can inject its
    own resolver bean instead.
  - Guards get no `CommandContext` at all.
  - An accessor can come later without breaking anything.

## Rules

- `ArgumentResolver<T>` lives in package `io.github.baevkir.sessionbot`, beside `AuthInterceptor`. Its one method is
  `Mono<T> resolve(CommandContext context)`, and `T` is read from the bean's generic type.
- `@Resolved` lives in package `annotation` and goes on a method parameter. `@Resolved Optional<T>` takes an empty
  result as `Optional.empty()`.
- **When it runs.** Each type a method takes is resolved once per invocation, before the method runs. Two parameters
  of one type, one of them `Optional`, share the value.
- **How it fails.**
  - An error from the resolver fails the update as the method's own error would: a `BotCommandException`, answered by
    the error handlers.
  - So does an empty result for a parameter that is not `Optional`.
- **Startup fails online and offline** on any of these mistakes in the code:
  - two resolvers of one type;
  - a resolver whose type cannot be read from its generic (a raw `@Bean`, for one);
  - a resolver for a type the library injects itself: `UpdateWrapper`, `Update`, `User`, `DynamicParameters`,
    `CommandContext`, `String`;
  - `@Resolved` together with `@Parameter`;
  - `@Resolved` on a type the library injects, or on a raw `Optional`;
  - `@Resolved` on a record component, since a record's components are answers.
- **Startup fails online only** on a `@Resolved` parameter whose type has no resolver. Offline it is not checked: a
  test context may lack the bean, as with guards and options providers.

## Approaches

- **A, chosen. Lazy, inside the invocation.**
  - `CommandsDispatcher.invoke` builds the arguments as now, leaving `null` at each `@Resolved` place.
  - When the method has any, its `invocation` becomes "resolve the method's types, fill the places, then call the
    method".
  - The existing `onErrorMap` turns a resolver's failure into the command's `BotCommandException`.
- **B. Before dispatch, for every method of the command.** Every step that only asks for an answer would pay for the
  lookup. Rejected.
- **C. Eagerly in `TelegramUpdateHandler`.** Every update would pay for every resolver. Rejected.

## Design

- **`ParameterDescriptor`** marks a `@Resolved` parameter with the type to resolve and whether it is `Optional`.
  - Such a parameter is neither an answer nor a `ParameterRecord`: `ParameterRecord.isParameterRecord` leaves it out.
  - `AnswerParameters` already counts only answers, so templates, counts, forms and options never see it.
- **`ResolvedChecks`** sits beside `RecordChecks` in `CommandsDispatcher.checked`, so it runs for all three kinds of
  method, online and offline. It holds the per-parameter rules.
- **`ArgumentResolvers`** is an internal bean in both auto-configurations and a `SmartInitializingSingleton`.
  - It finds every `ArgumentResolver` bean once and reads its type from the bean definition's resolvable type (the
    `@Bean` method's return type), else from the bean's class.
  - It fails startup on the resolver mistakes above.
  - It holds the resolvers by type.
  - The scan runs at the latest after the singletons exist, so it also runs when no method takes `@Resolved`. A
    dispatcher built earlier triggers it on first use.
- **`CommandsDispatcher`**
  - With `resolveBeans`, it checks that every `@Resolved` type of its methods has a resolver.
  - At invocation, it resolves through `ArgumentResolvers`.
  - It looks the bean up only when a method takes `@Resolved`, so code without the feature never touches it.

## Documentation

- README: a short section under the parameters, "Arguments of your own types", with the example above and the rules
  for `Optional`, failures and the checks.
- CHANGELOG 0.11.0 "Added".
- CLAUDE.md: the auto-injection bullet gains `@Resolved`.

## Tests

- **Resolving:**
  - an `@OnCommand`, an `@OnCallback` and a `@CommandFallback` method each get the resolved value;
  - two parameters of one type resolve once;
  - a step that asks for an answer does not resolve; the step that runs resolves once.
- **Failures:** an empty result fails the update with a `BotCommandException`, `Optional` gets `Optional.empty()`, and
  a resolver's error fails the update.
- **Resolver beans:** a component resolver and a `@Bean` lambda declared `ArgumentResolver<Caller>` both work.
- **Startup, online and offline:**
  - two resolvers of one type, a raw `@Bean` resolver and a resolver for `User` fail;
  - `@Resolved` with `@Parameter`, `@Resolved User` and `@Resolved` on a record component fail.
- **Startup, missing resolver:** `@Resolved` without a resolver fails online; an offline context starts.

## Left to the builder

The names of private helpers and of the descriptor's field, and how `invoke` fills the places.
