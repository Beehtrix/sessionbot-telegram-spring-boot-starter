# One menu order for `@BotCommand` and `@OnCommand`

Date: 2026-12-18 · Status: approved by the owner · Milestone 0.11.0 · Issue #167

## Intent

`/help` and the menus (the default one and `CommandMenuService`'s per-chat ones) list `/help`, then every
`@BotCommand` in the order `getBeansWithAnnotation` gives (registration order; `@Order` is not read), then every
`@OnCommand` command, which `CommandsFactory.registerCommands` appends. A command's place depends on its annotation,
and the app cannot change it.

This bites while apps move to `@OnCommand` (deprecated `@BotCommand`, #144). In family-iot, `bot-admin-starter` keeps
`/admin` and `/ai` on `@BotCommand` for now; once a bot moves its own commands to `@OnCommand`, they drop below the
starter's. The goal: a command keeps its place when it moves, and an app can place a starter's commands.

## The rule (decided by the owner)

- `/help` comes first.
- Then the commands of each bean that has any, the beans in the order Spring gives the beans it injects as a
  `List`: `@Order` or `@Priority` on the `@Bean` method, else `Ordered` or `@Order`/`@Priority` on the class. Beans of
  equal order keep registration order.
- A bean's commands: its `@BotCommand` command first, then its `@OnCommand` commands in declaration order, as today.
- `/help`, the default menu and `CommandMenuService` read one list, so they share the order.

## Also decided

- **No `@Order` on an `@OnCommand` method.** One rule: the bean's place, then declaration order. A command that
  belongs elsewhere in the menu goes on its own bean. Method-level ordering can be added later without breaking
  anything.
- **An app with one kind of command and no order on its command beans keeps its menu**, since registration order is
  what it had. Two apps see a change, both named under "Changed" in the CHANGELOG: one that mixes the two kinds (the
  point of the change) and one whose command beans carry `@Order` or `Ordered` for another reason.

## Approaches

- **A, chosen.** `HandlerMethods` already walks every bean in registration order. It also notes each command bean's
  order and command names, sorts the beans stably by order, and hands the names to a new
  `CommandsFactory.orderCommands`. That method sorts the shared command list in place before anything reads it.
- **B.** Sort `reactiveBotCommand`'s list by `@Order` and keep appending the `@OnCommand` commands. The two kinds
  still never interleave, so moving a command still moves it. Rejected.
- **C.** Order every bean with `ObjectProvider.orderedStream()`. It instantiates every bean in the context, lazy ones
  too. Rejected.

## Design

- A bean's order is `DefaultListableBeanFactory.getOrder(beanName, bean)`, public since Spring 7.0. It runs Spring's
  own lookup for an injected `List`: the definition's order attribute, the `@Bean` method, the target type, then
  the instance. A `PriorityOrdered` bean comes before the rest, as in Spring's comparator. A singleton registered
  without a definition is ordered by its instance alone. The review changed this: the first version copied the
  lookup from an older Spring and missed the definition's order attribute, which is how an app moves a starter's
  bean.
- `HandlerMethods.afterSingletonsInstantiated`:
  - keeps a `CommandBean(priority, order, names)` for each bean that is a `@BotCommand` or has `@OnCommand` methods;
  - after the walk, sorts them stably, `PriorityOrdered` first, then by order, and flattens the names;
  - calls `registerCommands(commands)`, then `orderCommands(names)`.
- `CommandsFactory.orderCommands(List<String> names)` sorts the list `HelpCommand` was built with stably, by each
  command's position in `names`. A command it does not name keeps its relative order after the named ones.
- Timing: `HandlerMethods` is a `SmartInitializingSingleton`. It runs before `DefaultMenu` (a `SmartLifecycle`)
  sends the menu, and before `BotRegistration` starts polling. The offline `CommandChecks` runs the same
  `HandlerMethods` over its own factory, so it gets the same order. Offline sends nothing, so no test can see it
  there.

## Documentation

- README, "The menu": rewrite the paragraph for the one rule, with `@Order` to place a starter's commands.
- README, "Migrating from `@BotCommand`": replace "In the menu, the command moves after the remaining
  `@BotCommand`s." with "the command keeps its place in the menu".
- CHANGELOG 0.11.0:
  - make the same replacement under "Deprecated";
  - add a "Changed" entry for the new order.
- CLAUDE.md: replace the last sentence of the `@OnCommand` bullet with the new rule.
- `CommandsFactory.registerCommands` javadoc: drop "after the `@BotCommand`s".

## Tests

- **Both kinds:** a mixed app follows registration order, and `/help` and the default menu show the same order.
- **Order on the class:** `@Order` on an `@OnCommand` bean and on a `@BotCommand` class moves them up.
- **`Ordered`:** an `Ordered` bean takes its place.
- **`@Order` on a `@Bean` method** places its bean, and so does the definition's order attribute set by a
  `BeanFactoryPostProcessor`.
- **`PriorityOrdered`:** such a bean comes before an `@Order(1)` one.
- **One bean, both kinds:** a `@BotCommand` class with `@OnCommand` methods lists its own command first, at its bean's
  place.
- **Proxies and plain singletons:** a CGLIB-proxied bean keeps the `@Order` on its class, and a singleton registered
  without a bean definition is listed.
- **Unchanged order:** an app with only `@BotCommand`s keeps its order.
- **`orderCommands` itself:** it reorders `HelpCommand`'s list too and leaves commands it does not name last.

## Left to the builder

The names of private helpers, and how the loop in `HandlerMethods` is restructured to note `@BotCommand`-only beans.
