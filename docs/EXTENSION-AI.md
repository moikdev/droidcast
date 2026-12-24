# AI for extensions

Extensions from Raycast Store can use the AI provider you set up in Droidcast. Part of [#7](https://github.com/moikdev/droidcast/issues/7). Setting up a provider is described in [AI chat and text actions](AI-CHAT.md).

## What works

| API | Android |
| --- | --- |
| `AI.ask(prompt)` | Returns a promise for the whole reply |
| `answer.on("data", …)` | Gets the reply in pieces. Together they are exactly the reply |
| `signal` | Aborting it closes the connection and rejects with `AbortError` |
| `creativity` | Sent as a temperature: `none` 0, `low` 0.5, `medium` 1, `high` 1.5, `maximum` 2, or a number from 0 to 2. Half of that for Anthropic, whose range ends at 1. If the model refuses a temperature, Droidcast asks once more without one |
| `model` | Ignored. Every request uses the model and effort chosen in AI settings, because Raycast's model names mean nothing to your provider. `AI.Model` is empty, so `AI.Model["…"]` is `undefined` |
| `environment.canAccess(AI)` | True when a provider is set up. It turns false for the rest of the run if you choose **Cancel** in the question below |
| `useAI` from `@raycast/utils` | Works. It only needs `AI.ask` |

## Your permission

The first time an extension asks, Droidcast shows a question with the names of the extension and the service that receives the text. Nothing is sent before you choose **Allow**. The question starts on **Cancel**, so an Enter meant for something else allows nothing. After **Cancel**, the extension cannot ask again until you run it again.

- The answer counts for one extension and one provider address. Another provider or address asks again. Another model at the same address does not.
- **Stop AI access** in Raycast Store → Installed takes it back. So does uninstalling the extension.
- After you allow it, the extension decides what it sends and how often. Every request can cost money at your provider.
- The extension gets the reply and nothing else: not the key, the provider, its address, the model or your chats. Error messages name neither the address nor the provider's own explanation, which can include account details. To see that explanation, ask something in AI chat.
- Requests use the same connection rules as [AI chat](AI-CHAT.md#set-up): HTTPS, or a server on this device that you allowed.
- Nothing an extension asks is added to your saved chats. MCP tools and custom instructions are not used.

Without a provider, the request fails with “No AI provider is set up. Choose Set up AI in Droidcast.” A bar under the command offers **Set up AI**. The bar also appears when a command only checks for AI, because extensions often blame a missing Raycast subscription.

## Limits

| Item | Limit |
| --- | --- |
| Prompt | 100,000 characters |
| Reply | 200,000 characters |
| One reply | 5 minutes, or 90 seconds without data |
| At the same time | 3 for each command. Up to 29 more wait, then `AI.ask` rejects |

Closing the command, or leaving it with Back or Escape, ends its requests. A provider can still charge for a reply that was cut off. A reply that reaches the model's own length limit is returned as it is.

## Not implemented

- AI Extensions: the `tools` in an extension's `package.json`, for use in Raycast AI chat.
- `AI.refreshModels` and `AI.experimental_decide`. The upstream runtime rejects them.
- Choosing a model for each extension.

## How it works

The upstream runtime's own `AI.ask` only rejects, and that file is unchanged. [`android-runtime.js`](../app/src/main/assets/android-runtime.js) already stands between an extension and `@raycast/api`. It now hands out an `AI` whose `ask` goes to [`ExtensionAi.kt`](../app/src/main/java/dev/tinycast/android/extensions/ExtensionAi.kt). Permission, limits and the provider are checked there, in native code, because an extension can call the bridge directly.
