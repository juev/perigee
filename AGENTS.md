# Perigee agent instructions

## Google Play

- Keep the short and full store descriptions and each new release's notes in every language supported by [the Android interface](app/src/main/res/xml/locale_config.xml). When adding an interface language, add its Play listing too.
- Keep the source text in [`fastlane/metadata/android`](fastlane/metadata/android) and check it against Play Console before submitting. The current Play locales are `en-US`, `ru-RU`, `zh-CN`, `es-419`, `hi-IN`, `id`, and `pt-BR`. The metadata directory for `ru-RU` is `ru`.
- In every store description, state that local reading works offline without an account or server and that connecting to bookOrbit for sync is optional.
