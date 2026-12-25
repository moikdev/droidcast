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

The first time an extension asks, Droidcast shows a question with the names of the extension and the service that receives the text. Nothing is sent before you choose **Allow**. The question starts on **Cancel**, and **Allow** does nothing in the first half second or within half a second of typing, so keys meant for something else allow nothing. After **Cancel**, the extension cannot ask again until you run it again. Starting its own commands does not count.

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

Closing the command, or leaving it with Back or Escape, ends its requests. Switching to another app does not: the command stays open behind it, and an extension you allowed can go on asking until you open Droidcast again or Android ends it. A provider can still charge for a reply that was cut off. A reply that reaches the model's own length limit is returned as it is.

## Not implemented

- AI Extensions: the `tools` in an extension's `package.json`, for use in Raycast AI chat.
- `AI.refreshModels` and `AI.experimental_decide`. The upstream runtime rejects them.
- Choosing a model for each extension.

## Checked with Store extensions

Installed from Raycast Store through the app on an Android 16 tablet emulator, at commit `05661028`. The provider was a mock server on the development computer that returns fixed text. **No real provider or key was used.**

| Command | What happened |
| --- | --- |
| Lorem Ipsum, `ai-generate` (`AI.ask`) | Without a provider it says “You don't have access to AI.”, and the bar under it leads to AI settings. After **Cancel** it says it failed, and the server received nothing. After **Allow** the clipboard held exactly the server's text. A second run did not ask again |
| Lucide Icons Search, `index` (`useAI`) | Sent one prompt of 31,376 characters, and the grid showed the three icons the server named |

In Lucide Icons Search the question opened while a search was still being typed, so only “somewhere” of “somewhere to sleep” reached the search field. The rest has to be typed again.

Archive SHA-256: Lorem Ipsum `3dc00fdb93783a8592b4351653a36ff70d7fe97870cfb18c59575370a321fc35`, Lucide Icons Search `9c51bb748e90406672d917aeaf46fec0e1b7136475dd14eb955d4403546794a9`.

Device tests with a local fake provider cover streaming, abort, closing the command, the limits, refusals and calls that skip the JavaScript side. Not checked: a real provider, Android 8, TalkBack and physical devices.

| No provider yet | The question |
| --- | --- |
| ![Lorem Ipsum without a provider, with the Set up AI bar](screenshots/extension-ai/tablet-no-provider.png) | ![The question before the first request, on a tablet](screenshots/extension-ai/tablet-consent.png) |

| Icons found through `useAI` | Taking it back |
| --- | --- |
| ![Lucide Icons Search showing three icons](screenshots/extension-ai/tablet-lucide.png) | ![Stop AI access in Raycast Store](screenshots/extension-ai/tablet-access.png) |

| Phone, light | Phone, 200% text |
| --- | --- |
| ![The question on a phone in light appearance](screenshots/extension-ai/phone-consent-light.png) | ![The question on a phone with 200% text](screenshots/extension-ai/phone200-consent.png) |

## How it works

The upstream runtime's own `AI.ask` only rejects, and that file is unchanged. [`android-runtime.js`](../app/src/main/assets/android-runtime.js) already stands between an extension and `@raycast/api`. It now hands out an `AI` whose `ask` goes to [`ExtensionAi.kt`](../app/src/main/java/dev/tinycast/android/extensions/ExtensionAi.kt). Permission, limits and the provider are checked there, in native code, because an extension can call the bridge directly.
