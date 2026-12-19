# Arguments of the app's own types Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A command, fallback or action method takes `@Resolved T` for any type the app has an `ArgumentResolver<T>`
for. The value is resolved when the method runs (#170).

**Architecture:**
- `ParameterDescriptor` marks a `@Resolved` parameter, and `ResolvedChecks` holds the per-parameter rules.
- The internal bean `ArgumentResolvers` finds and checks the resolver beans.
- `CommandsDispatcher.invoke` resolves the method's types inside its `invocation`, before calling the method.

**Tech Stack:** Java 25, Spring Boot 4.1 (Spring Framework 7.1), Reactor, JUnit 5, AssertJ, Maven.

**Spec:** `docs/superpowers/specs/2026-12-19-argument-resolvers-design.md`

## Global Constraints

- New features are opt-in. Every existing test passes unchanged, and code without `@Resolved` never looks the
  `ArgumentResolvers` bean up.
- The build fails on any compiler warning. A test bean that needs a raw type carries `@SuppressWarnings("rawtypes")`.
  Tests that use `@BotCommand` or `@CommandMethod` carry `@SuppressWarnings("removal")`.
- Code style from CLAUDE.md:
  - no one-letter identifiers;
  - class members ordered public first, private records last;
  - javadoc of a sentence or two.
- Commits:
  - no AI attribution;
  - never stage `target/`, `.idea/` or `.DS_Store`;
  - `git add` every new file.
- Tests: `mvn -q test -Dtest=<Classes>` per step. At the end of each task run `mvn test`, and read the warnings with
  `grep '^\[WARNING\] .*\.java:\['`.

## Review Focus

1. **A `@Bean` method that returns a lambda declared `ArgumentResolver<Caller>`** has its type read from the method's
   return type, not from the lambda's class. Pinned in Task 1 (`aLambdaBeanResolverIsFound`).
2. **A record type with `@Resolved`** is never a `ParameterRecord`. Without the marker it stays one, as today. Pinned
   in Task 1 by every test, since `Caller` is a record.
3. **A resolver's error or an empty result after `close()`** fails the update through the error handlers, as the
   method's own asynchronous error does. The conversation was already closed before the invocation, so nothing is
   left open. Pinned in Task 2 (`anEmptyResultFailsTheUpdate`, `aResolverErrorFailsTheUpdate`).
4. **A step that only asks for an answer** never calls a resolver. Pinned in Task 2 (`anAskingStepDoesNotResolve`).
5. **The offline context** runs the code checks (`ResolvedChecks`, `ArgumentResolvers`' scan), but never the
   missing-resolver check. Pinned in Task 1 (`aResolvedParameterWithoutAResolverStartsOffline`).

---

### Task 1: The API and the startup checks

**Files:**
- Create: `src/main/java/io/github/baevkir/sessionbot/ArgumentResolver.java`
- Create: `src/main/java/io/github/baevkir/sessionbot/annotation/Resolved.java`
- Create: `src/main/java/io/github/baevkir/sessionbot/internal/ResolvedArgument.java`
- Create: `src/main/java/io/github/baevkir/sessionbot/internal/ResolvedChecks.java`
- Create: `src/main/java/io/github/baevkir/sessionbot/internal/ArgumentResolvers.java`
- Modify:
  - `internal/ParameterDescriptor.java` (`handleParameter`);
  - `internal/ParameterRecord.java` (`isParameterRecord`);
  - `internal/CommandsDispatcher.java` (`checked`, constructor);
  - `autoconfigure/SessionBotAutoConfiguration.java` and `autoconfigure/SessionBotOfflineAutoConfiguration.java` (the
    bean).
- Test: `src/test/java/io/github/baevkir/sessionbot/autoconfigure/ResolvedArgumentsTest.java` (new)

**Interfaces:**
- Produces:
  - `public interface ArgumentResolver<T> { Mono<T> resolve(CommandContext context); }`. Javadoc: "Resolves an argument
    of the app's own type for a `@Resolved` parameter, once per invocation of the method that takes it."
  - `@Retention(RUNTIME) @Target(PARAMETER) @Documented public @interface Resolved`. Javadoc: "The parameter's value
    comes from the `ArgumentResolver` of its type, or of `Optional`'s type, which takes an empty result."
  - `record ResolvedArgument(Class<?> type, boolean optional)`, package-private in `internal`.
  - `ParameterDescriptor.getResolved()`: the `ResolvedArgument`, `null` unless the parameter is `@Resolved`.
  - `public class ArgumentResolvers implements SmartInitializingSingleton` in `internal`:
    - `public ArgumentResolvers(ApplicationContext applicationContext)`;
    - `public boolean resolves(Class<?> type)`;
    - `public Mono<Object> resolve(Class<?> type, CommandContext context)`, which Task 2 uses;
    - the bean is named `sessionbotArgumentResolvers` in both auto-configurations.

- [ ] **Step 1: Write the failing tests in `ResolvedArgumentsTest`**

The test class has two runners, as `OnCommandHandlersTest` (`activeRunner`) and `OfflineCommandChecksTest`
(`offline`) build them, and the same `assertFails` helper.

The test beans are public static nested types:
- `record Caller(String name)`.
- `CallerArgument implements ArgumentResolver<Caller>`: resolves `new Caller(context.getUser().getUserName())` and
  counts its calls in an `AtomicInteger calls` field.
- `SecondCallerArgument implements ArgumentResolver<Caller>`.
- `UserArgument implements ArgumentResolver<User>`.
- `LambdaResolverConfiguration`, a `@Configuration(proxyBeanMethods = false)` with `@Bean ArgumentResolver<Caller>
  callerArgument()` returning `context -> Mono.just(new Caller("lambda"))`.
- `RawResolverConfiguration`, the same with `@Bean @SuppressWarnings("rawtypes") ArgumentResolver rawResolver()`.
- `CallerCommands`: `@OnCommand(value = "whoami", description = "Who am I")
  SendMessage whoami(@Resolved Caller caller)`, which replies `caller.name()`.
- The misdeclared methods, each `@OnCommand(value = "bad", description = "Bad")`:
  - `ResolvedWithParameter`: `bad(@Resolved @Parameter("caller") Caller caller)`;
  - `ResolvedUser`: `bad(@Resolved User from)`;
  - `ResolvedRawOptional`: `bad(@Resolved @SuppressWarnings("rawtypes") Optional caller)`;
  - `ResolvedComponent`: `bad(Order order)` with `record Order(@Resolved Caller caller, @Parameter("item") String
    item)`.

The tests:
- `aComponentResolverIsFound`:
  - `activeRunner` with `CallerArgument` and `CallerCommands`;
  - `hasNotFailed`, and `context.getBean(ArgumentResolvers.class).resolves(Caller.class)` is true.
- `aLambdaBeanResolverIsFound`:
  - `activeRunner.withUserConfiguration(LambdaResolverConfiguration.class).withBean(CallerCommands.class)`;
  - `hasNotFailed`, and `resolves(Caller.class)`.
- `twoResolversOfOneTypeFail`, run on both runners:
  - `withBean("callerArgument", …)` and `withBean("secondCallerArgument", …)`;
  - fails naming `Caller`, `callerArgument` and `secondCallerArgument`.
- `aResolverWithoutItsTypeFails`:
  - `offline.withUserConfiguration(RawResolverConfiguration.class)`;
  - fails naming `rawResolver` and "the type it resolves".
- `aResolverForAnInjectedTypeFails`:
  - `offline.withBean("userArgument", UserArgument.class)`;
  - fails naming `userArgument` and `User`.
- `resolvedWithParameterFails`:
  - `offline.withBean(ResolvedWithParameter.class)`;
  - fails naming `bad`, `caller`, `@Resolved` and `@Parameter`.
- `aResolvedInjectedTypeFails`:
  - `offline.withBean(ResolvedUser.class)`;
  - fails naming `from` and "the library injects".
- `aResolvedRawOptionalFails`:
  - `offline.withBean(ResolvedRawOptional.class)`;
  - fails naming `caller` and `Optional`.
- `aResolvedRecordComponentFails`:
  - `offline.withBean(ResolvedComponent.class)`;
  - fails naming `caller`, `Order` and "take it as a parameter of the method".
- `aResolvedParameterWithoutAResolverFailsOnline`:
  - `activeRunner.withBean(CallerCommands.class)`;
  - fails naming `whoami`, `Caller` and `ArgumentResolver`.
- `aResolvedParameterWithoutAResolverStartsOffline`:
  - `offline.withBean(CallerCommands.class)`;
  - `hasNotFailed`.

- [ ] **Step 2: Run them to see them fail**

Run: `mvn -q test -Dtest=ResolvedArgumentsTest`
Expected: compilation errors, `cannot find symbol` for `ArgumentResolver`, `Resolved` and `ArgumentResolvers`.

- [ ] **Step 3: Add `ArgumentResolver`, `@Resolved` and `ResolvedArgument`, as the Interfaces block gives them**

- [ ] **Step 4: Mark the parameter in `ParameterDescriptor.handleParameter`**

- A parameter with `@Resolved` and without `@Parameter` gets `resolved(new ResolvedArgument(type, optional))`.
- `optional` is true for `Optional`. Its type is then `ResolvableType.forMethodParameter(...)`'s first generic,
  which is `null` for a raw `Optional`.
- `ParameterRecord.isParameterRecord` returns false for a `@Resolved` parameter.

- [ ] **Step 5: Implement `ResolvedChecks`**

`static void check(String commandId, MethodDescriptor method)`. It throws `IllegalStateException` with the messages
`RecordChecks.misconfigured` builds: command id, method and parameter names. It fails on:
- `@Resolved` together with `@Parameter`;
- a type in `RecordChecks`' injected set or `String` ("the library injects …");
- a raw `Optional`;
- a record parameter, not `@Resolved`, whose canonical constructor has a `@Resolved` parameter. `@Resolved` on a
  component lands there, since `@Resolved` targets parameters only. The message ends "…; take it as a parameter of the
  method".

Call it in `CommandsDispatcher.checked` before `RecordChecks.check`, for the methods and the fallback. A misplaced
`@Resolved` then reads before a record's own message: `Order`'s `Caller` component would otherwise fail as "a record
not expanded into answers".

- [ ] **Step 6: Implement `ArgumentResolvers` and register it**

- **The scan.** It is lazy and memoized, runs in `afterSingletonsInstantiated` and on the first `resolves` or
  `resolve`.
  - Each name from `getBeanNamesForType(ArgumentResolver.class)`: its type is the merged definition's
    `getResolvableType()` when the factory has the definition, else `ResolvableType.forInstance(bean)`. The resolved
    type is `.as(ArgumentResolver.class).getGeneric(0).resolve()`.
  - It fails on a `null` type ("declare the type it resolves") and on an injected type.
  - It fails on two names for one type, naming both.
  - It keeps a `Map<Class<?>, ArgumentResolver<?>>` of the instances.
- **`resolve(type, context)`** returns `Mono.from(resolver.resolve(context))` as `Mono<Object>`. A type without a
  resolver gives an error `Mono` with an `IllegalStateException`.
- **Registration.**
  - `@Bean public ArgumentResolvers sessionbotArgumentResolvers(ApplicationContext applicationContext)` in both
    auto-configurations.
  - The online one is not `@ConditionalOnMissingBean`: it is internal, as `CommandsFactory` is.
- **`CommandsDispatcher`**, with `resolveBeans`, for every method and the fallback with a `@Resolved` parameter: get the
  bean and fail when `resolves(type)` is false.
  - Message: `"Command '<id>', method <name>: no ArgumentResolver<<Type>> bean resolves the @Resolved parameter
    <param>"`.

- [ ] **Step 7: Run them to see them pass**

Run: `mvn -q test -Dtest=ResolvedArgumentsTest`
Expected: all pass.

- [ ] **Step 8: Run the whole suite, warnings included**

Run: `mvn test > target/suite.log 2>&1; tail -30 target/suite.log; grep '^\[WARNING\] .*\.java:\[' target/suite.log`
Expected:
- `BUILD SUCCESS`, `Failures: 0, Errors: 0`;
- no warning lines.

- [ ] **Step 9: Commit**

```bash
git add src/main/java/io/github/baevkir/sessionbot/ArgumentResolver.java \
  src/main/java/io/github/baevkir/sessionbot/annotation/Resolved.java \
  src/main/java/io/github/baevkir/sessionbot/internal/ResolvedArgument.java \
  src/main/java/io/github/baevkir/sessionbot/internal/ResolvedChecks.java \
  src/main/java/io/github/baevkir/sessionbot/internal/ArgumentResolvers.java \
  src/main/java/io/github/baevkir/sessionbot/internal/ParameterDescriptor.java \
  src/main/java/io/github/baevkir/sessionbot/internal/ParameterRecord.java \
  src/main/java/io/github/baevkir/sessionbot/internal/CommandsDispatcher.java \
  src/main/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotAutoConfiguration.java \
  src/main/java/io/github/baevkir/sessionbot/autoconfigure/SessionBotOfflineAutoConfiguration.java \
  src/test/java/io/github/baevkir/sessionbot/autoconfigure/ResolvedArgumentsTest.java
git commit -m "feat: ArgumentResolver and @Resolved, with their startup checks (#170)"
```

### Task 2: Resolving when the method runs

**Files:**
- Modify: `src/main/java/io/github/baevkir/sessionbot/internal/CommandsDispatcher.java` (`invoke`)
- Test: `src/test/java/io/github/baevkir/sessionbot/autoconfigure/ResolvedArgumentsTest.java`

**Interfaces:**
- Consumes: `ParameterDescriptor.getResolved()`, `ResolvedArgument` and `ArgumentResolvers.resolve(Class<?>,
  CommandContext)` from Task 1.

- [ ] **Step 1: Write the failing tests**

New test beans:
- `record Guest(String name)` with `EmptyGuestArgument`, which returns `Mono.empty()`;
- `record Broken(String name)` with `BrokenArgument`, which returns `Mono.error(new IllegalStateException("db
  down"))`;
- `@CallbackAction("rv") record Reveal(String id)`;
- `ResolvedHandlers`, a bean with:
  - `@OnCallback SendMessage reveal(Reveal action, @Resolved Caller caller)`, which replies `id:name`;
  - `@OnCommand(value = "pick", description = "Pick", arguments = "go") SendMessage go()`, and
    `@CommandFallback("pick") SendMessage stale(@Resolved Caller caller)`, which replies `stale:name`;
  - `@OnCommand(value = "twice", description = "Twice") SendMessage twice(@Resolved Caller caller, @Resolved
    Optional<Caller> again)`, which replies `name:againName`;
  - `@OnCommand(value = "greet", description = "Greet") SendMessage greet(@Parameter("name") String name, @Resolved
    Caller caller)`, which replies `name:callerName`;
- `GuestCommands`, each command with a description, with:
  - `@OnCommand("guest") SendMessage guest(@Resolved Guest guest)`;
  - `@OnCommand("maybe") SendMessage maybe(@Resolved Optional<Guest> guest)`, which replies `guest.map(Guest::name)
    .orElse("none")`;
- `BrokenCommands`, with a described `@OnCommand("broken") SendMessage broken(@Resolved Broken broken)`.

Each test runs one command through `context.getBean(CommandsFactory.class).getCommand(name).process(ConversationState
.forCommand(...))`, as `OnCommandHandlersTest` does. The fixtures' sender is `tester`. The tests:
- `aCommandMethodGetsTheResolvedValue`: `/whoami` gives `tester`.
- `anActionHandlerGetsTheResolvedValue`: `buttonCommandWrapper("/rv?7")` gives `7:tester`.
- `aFallbackGetsTheResolvedValue`: `buttonCommandWrapper("/pick?old")` gives `stale:tester`.
- `twoParametersOfOneTypeResolveOnce`: `/twice` gives `tester:tester`, and `CallerArgument.calls` is 1.
- `anAskingStepDoesNotResolve`:
  - `/greet` asks for `name`, and `calls` is 0;
  - a fresh `/greet?Bob` gives `Bob:tester`, and `calls` is 1.
- `anEmptyResultFailsTheUpdate`: `/guest` fails with a `BotCommandException` whose cause names `Guest`.
- `anOptionalTakesAnEmptyResult`: `/maybe` gives `none`.
- `aResolverErrorFailsTheUpdate`: `/broken` fails with a `BotCommandException` whose root cause message is `db down`.

- [ ] **Step 2: Run them to see them fail**

Run: `mvn -q test -Dtest=ResolvedArgumentsTest`
Expected:
- the resolving tests fail: the method gets `null`, so `caller.name()` throws, or the invocation fails;
- `anAskingStepDoesNotResolve` and the failure tests fail for the same reason;
- `anOptionalTakesAnEmptyResult` fails: `Optional` gets `null`.

- [ ] **Step 3: Resolve in `CommandsDispatcher.invoke`**

- In the argument loop, a parameter with `getResolved() != null` adds `null` and its index to a list of resolved
  places. Put it before the injected-type branches, which never see it.
- When the list is empty, the `invocation` stays exactly as now.
- Otherwise the `invocation` is `Mono.defer` of the following, keeping the existing `flatMapMany` and `onErrorMap`:
  - resolve each distinct `type()` once, in declaration order, through `applicationContext.getBean(ArgumentResolvers
    .class).resolve(type, context)`;
  - an empty result becomes `Optional.empty()` for an optional place;
  - for any other place, it becomes an `IllegalStateException("The ArgumentResolver of <Type> gave no value for the
    parameter <name>")`;
  - an optional place takes `Optional.ofNullable(value)`;
  - then call the method with the filled `args`.

- [ ] **Step 4: Run them to see them pass**

Run: `mvn -q test -Dtest=ResolvedArgumentsTest`
Expected: all pass.

- [ ] **Step 5: Run the whole suite, warnings included**

Same command as Task 1 Step 8. Expected: `BUILD SUCCESS`, no warning lines.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/io/github/baevkir/sessionbot/internal/CommandsDispatcher.java \
  src/test/java/io/github/baevkir/sessionbot/autoconfigure/ResolvedArgumentsTest.java
git commit -m "feat: resolve @Resolved parameters when the method runs (#170)"
```

### Task 3: Documentation

**Files:**
- Modify: `README.md` (a new `### Arguments of your own types` after the parameter injection text in "Parameters")
- Modify: `CHANGELOG.md` (0.11.0 "Added")
- Modify: `CLAUDE.md` (the auto-injection bullet in "Command dispatch & argument matching")

**Interfaces:**
- Consumes: the API and rules from Tasks 1 and 2.

- [ ] **Step 1: README section**

The section holds:
- the spec's example: the `CallerArgument` component and the `@OnCallback` method;
- that the value is resolved once per invocation, when the method runs, never on a step that asks for an answer;
- that an empty result fails the update unless the parameter is `Optional<T>`, and a resolver's error fails it as the
  method's own would;
- that the bare handlers, options providers and renderers inject the resolver bean itself;
- the startup checks, in one sentence.

- [ ] **Step 2: CHANGELOG, under 0.11.0 "Added"**

> - `@Resolved` parameters of the app's own types (#170): an `ArgumentResolver<T>` bean resolves `T` once when a
>   command, fallback or action method that takes `@Resolved T` runs; `@Resolved Optional<T>` takes an empty result.
>   Startup fails on two resolvers of one type, a resolver whose type it cannot read, a misplaced `@Resolved`, and,
>   with a token, on a `@Resolved` type without a resolver.

- [ ] **Step 3: CLAUDE.md**

After the auto-injection bullet ("Method params can also be auto-injected …"), add:

> A `@Resolved` parameter (`ParameterDescriptor.getResolved`, `Optional<T>` allowed) gets the value of the app's
> `ArgumentResolver<T>`. `ArgumentResolvers` (an internal bean, online and offline) finds the resolvers and fails
> startup on two of one type, a raw one, or one for an injected type. `ResolvedChecks` fails startup on a misplaced
> `@Resolved`, and `CommandsDispatcher`, with `resolveBeans`, on a type without a resolver. `invoke` resolves each
> type once inside the `invocation`, so a prompting step never resolves, and a failure or an empty result is the
> command's `BotCommandException`.

- [ ] **Step 4: Run the whole suite**

Run: `mvn test > target/suite.log 2>&1; tail -5 target/suite.log`
Expected: `BUILD SUCCESS`.

- [ ] **Step 5: Commit**

```bash
git add README.md CHANGELOG.md CLAUDE.md
git commit -m "docs: @Resolved parameters of the app's own types (#170)"
```
