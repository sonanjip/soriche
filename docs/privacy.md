# Privacy and permissions · 개인정보와 권한

Notification access gives the Android listener the notifications the OS makes available. Soriche stores and processes content only for selected profile/package pairs. Soriche's own notifications are excluded. Exception items may appear in the archive and have observable removal events. They bypass model calls and learning eligibility. Android may hide sensitive content and work-profile notifications.

Room stores snapshots, observations, configuration, and rule history. Attachment previews use internal app files. Soriche requests no Internet permission. Classification text and the idle worker's bounded examples go to the on-device OndolSaem service over its SDK. Android backup and device transfer exclude app data. Notification content is not included in app logs. The optional archive lock uses the device credential, so a device PIN, password, or pattern is required. Turning this lock on blocks screenshots and screen recording inside Soriche. Both are allowed by default.

Archive retention defaults to seven days and offers one, seven, or thirty days. The image budget is 256 MiB. Delete an archived item to remove its observations, images, and future learning input. The settings action to delete all records also clears the learned rules and learning history. User authored configuration and protections remain available. A user who writes notification text into a manual rule or keyword can remove that text from its editor.

---

알림 접근 권한을 허용하면 안드로이드가 제공하는 알림을 리스너가 받습니다. 선택한 프로필과 패키지의 내용만 보관하고 처리하며 소리체 자체 알림은 제외합니다. 예외 알림은 보관함과 관찰 기록에 남을 수 있지만 모델 처리와 학습 대상에서는 제외됩니다. 안드로이드는 민감 정보와 업무 프로필 알림을 가릴 수 있습니다.

스냅샷, 행동 기록, 설정, 규칙 이력은 Room에 저장합니다. 첨부 미리보기는 앱 전용 파일로 보관합니다. 인터넷 권한을 요청하지 않습니다. 분류 텍스트와 유휴 학습의 제한된 사례는 온돌샘 SDK를 통해 기기 내 모델로 전달됩니다. 앱 데이터는 시스템 백업과 기기 이전에서 제외하며 앱 로그에 알림 본문을 기록하지 않습니다. 보관함을 잠그려면 기기에 PIN, 비밀번호, 패턴 중 하나가 설정되어 있어야 합니다. 잠금을 켜면 소리체 화면의 캡처와 녹화를 차단합니다. 기본 설정에서는 둘 다 허용합니다.

보관 기간은 기본 7일이며 1일, 7일, 30일을 선택할 수 있습니다. 이미지 상한은 256MiB입니다. 보관 항목을 삭제하면 관찰 기록, 이미지, 이후 학습 입력에서도 삭제됩니다. 전체 삭제는 학습 규칙과 학습 이력도 지웁니다. 사용자가 작성한 설정과 보호 조건은 해당 편집 화면에서 관리할 수 있습니다.

Category corrections follow archive retention and are removed when the archived item is deleted. A correction is classification context and does not count as a signal that the user wanted the notification removed.

분류 교정 기록에는 보관함의 보존 기간이 적용됩니다. 보관 항목을 삭제하면 교정 기록도 삭제됩니다. 교정은 분류 참고 사례이며 원본 삭제 의사의 근거로 쓰지 않습니다.

Soriche declares `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` only to show Android's exemption dialog when you tap the button in setup or Settings. It reads whether Soriche and OndolSaem are exempt and changes nothing on its own.

소리체는 설정 안내나 설정 화면에서 버튼을 눌렀을 때 안드로이드의 배터리 최적화 제외 요청 창을 띄우려고 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 권한을 선언합니다. 소리체와 온돌샘의 제외 여부만 읽고, 스스로 바꾸지는 않습니다.

For chat notifications, Soriche also stores whether the app marked the conversation as a group chat. It is used only to tell personal from group messages.

대화형 알림은 앱이 단체 대화로 표시했는지도 함께 저장합니다. 개인연락과 단체연락을 구분하는 데만 씁니다.

Soriche keeps a failure log of AI tasks (learning and classification): when it failed, which task and step, the kind of error, the model id and a short error message. It never contains notification text, prompts or model output. The learning history keeps the same validated rule summary that the Rules tab shows (app, category, channel or topic condition, action, counts) for each finished learning pass, also when nothing changed, and goes with the retention period and Clear all. It is deleted with the retention period and by Clear all.

실패 내역은 AI 작업(학습·분류)이 실패한 시각, 작업과 단계, 오류 종류, 모델 id, 짧은 오류 메시지만 저장합니다. 알림 내용·프롬프트·모델 출력은 담지 않으며, 보관 기간이 지나거나 전체 삭제하면 지워집니다.

The removal summary is Soriche's own notification. It shows the app names, categories and titles of notifications Soriche removed; on the lock screen it shows only the count.

정리 요약 알림은 소리체 자체 알림입니다. 소리체가 지운 알림의 앱 이름·카테고리·제목을 보여 주며, 잠금 화면에는 개수만 표시합니다.
