package com.socialvoid.app.feature.legal

data class LegalSection(val title: String, val paragraphs: List<String> = emptyList(), val bullets: List<String> = emptyList())
data class LegalDocument(val title: String, val effective: String, val intro: String, val sections: List<LegalSection>)

object LegalContent {
    private const val EFFECTIVE = "4 December 2026"

    val privacy = LegalDocument(
        title = "Privacy Policy",
        effective = EFFECTIVE,
        intro = "This Privacy Policy explains what information Social Void (\"we\", \"the service\") collects when you use the Social Void app, " +
            "how it is used, who it is shared with, and the choices you have. By using Social Void you agree to the practices described here.",
        sections = listOf(
            LegalSection(
                "1. Information you give us",
                bullets = listOf(
                    "Account details: your email address, username, display name and the sign-in method you use (email and password, Google or GitHub). Passwords are handled by Firebase Authentication and are never sent to or stored by our servers.",
                    "Profile details you choose to add: avatar, banner, bio, website, status and accent colour.",
                    "Content you create: posts, comments, reactions, saved posts, drafts, and the photos, videos, GIF links and files you upload.",
                    "Private messages: the text and attachments you send in direct conversations, together with delivery and read state.",
                    "Reports you submit about content or accounts, including the reason and any details you write.",
                ),
            ),
            LegalSection(
                "2. Information collected automatically",
                bullets = listOf(
                    "Device and session information: a random device identifier created by the app, device model name, app version, approximate country (from the network), and when each session was created and last active. This lets you see and sign out your devices.",
                    "Push notification token from Firebase Cloud Messaging, if you allow notifications.",
                    "Presence: whether you are currently connected and when you were last seen, if you keep \"Show online status\" turned on.",
                    "Security and abuse signals: request rate counters and error logs. Logs never contain your password, tokens or message content.",
                ),
            ),
            LegalSection(
                "3. How we use information",
                bullets = listOf(
                    "To create and secure your account and keep you signed in.",
                    "To show your profile and content to the people your privacy settings allow, and to deliver your messages.",
                    "To send the notifications you have enabled.",
                    "To rank trending posts, hashtags and people using public activity counts (reactions, comments, replies and shares).",
                    "To enforce our Terms of Service: rate limiting, spam prevention, reviewing reports and moderating content.",
                    "To keep the service running, diagnose faults and plan capacity.",
                ),
                paragraphs = listOf("We do not sell your personal information, and we do not use it for third-party advertising."),
            ),
            LegalSection(
                "4. Who can see your information",
                bullets = listOf(
                    "Public accounts: your profile, posts marked Public, follower and following lists can be seen by other users.",
                    "Private accounts: only followers you approve can see your posts and follower lists. Your name, username, avatar and bio remain visible so people can request to follow you.",
                    "Posts marked Followers are visible to your accepted followers; posts marked Only me are visible to you alone.",
                    "Direct messages are visible only to the two participants. Messages are protected with HTTPS in transit, but they are not end-to-end encrypted, so they can be accessed by the service when legally required or when reviewing a report you or the other participant submitted.",
                    "Blocked accounts cannot see your profile or content, follow you or message you.",
                ),
            ),
            LegalSection(
                "5. Service providers",
                paragraphs = listOf("We rely on the following providers, who process data on our behalf under their own security and privacy commitments:"),
                bullets = listOf(
                    "Google Firebase — authentication and push notifications.",
                    "Cloudflare — API hosting (Workers and Durable Objects for real-time messaging) and media storage (R2).",
                    "Layerbase — managed PostgreSQL database hosting.",
                    "GitHub — sign-in, if you choose \"Continue with GitHub\".",
                ),
            ),
            LegalSection(
                "6. Retention",
                bullets = listOf(
                    "Your content stays until you delete it or delete your account.",
                    "Deleted messages are replaced with a \"Message deleted\" marker; their content is removed.",
                    "Session records are kept while active and for a limited period after sign-out for security purposes.",
                    "Reports and moderation records may be kept after account deletion where needed to prevent abuse, without your identifying details.",
                ),
            ),
            LegalSection(
                "7. Your choices and rights",
                bullets = listOf(
                    "Edit or delete your posts, comments, messages and profile at any time.",
                    "Make your account private, limit who can message or mention you, hide your online status and turn off read receipts in Settings → Privacy & safety.",
                    "Control notifications in Settings → Notifications, or turn them off in Android settings.",
                    "Download a copy of your data in Settings → Account → Download your data.",
                    "Delete your account in Settings → Account → Delete account. This permanently removes your profile, posts, comments and uploaded media; messages you sent appear as from \"Deleted user\".",
                ),
                paragraphs = listOf("Depending on where you live, you may have additional rights to access, correct, restrict or object to processing of your data. You can exercise them using the tools above or by contacting us."),
            ),
            LegalSection(
                "8. Security",
                paragraphs = listOf(
                    "All traffic between the app and our servers uses HTTPS. Access to private media uses short-lived signed links. Sign-in tokens are verified on every request and are never stored in the app's local database. No method of transmission or storage is completely secure, so we cannot guarantee absolute security.",
                ),
            ),
            LegalSection(
                "9. Children",
                paragraphs = listOf("Social Void is not intended for children under 13 (or the minimum age required in your country). We do not knowingly collect information from children. If you believe a child has created an account, please report it and we will remove it."),
            ),
            LegalSection(
                "10. Changes and contact",
                paragraphs = listOf(
                    "We may update this policy. When we make significant changes we will notify you in the app before they take effect.",
                    "Questions or requests about privacy can be sent through the in-app report tools or through the project's official GitHub repository.",
                ),
            ),
        ),
    )

    val terms = LegalDocument(
        title = "Terms of Service",
        effective = EFFECTIVE,
        intro = "These Terms govern your use of Social Void. By creating an account or using the app you agree to them. If you do not agree, do not use Social Void.",
        sections = listOf(
            LegalSection(
                "1. Your account",
                bullets = listOf(
                    "You must be at least 13 years old, or the minimum age of digital consent in your country.",
                    "Provide accurate information and keep your sign-in credentials secure. You are responsible for activity on your account.",
                    "Usernames must not impersonate others or infringe trademarks. We may reclaim usernames that violate these Terms.",
                    "You may delete your account at any time from Settings.",
                ),
            ),
            LegalSection(
                "2. Your content",
                paragraphs = listOf(
                    "You keep ownership of everything you post. By posting, you grant Social Void a worldwide, non-exclusive, royalty-free licence to host, store, display and distribute your content only as needed to operate the service and according to your privacy settings. The licence ends when you delete the content or your account, except for copies other users have legitimately shared or that we must keep by law.",
                    "You are responsible for your content and must have the rights to share it.",
                ),
            ),
            LegalSection(
                "3. Acceptable use",
                paragraphs = listOf("You agree not to use Social Void to:"),
                bullets = listOf(
                    "Harass, threaten, bully or incite violence or hatred against any person or group.",
                    "Post sexual content involving minors, non-consensual intimate imagery, or graphic violence intended to shock.",
                    "Share content that infringes someone else's copyright, trademark, privacy or other rights.",
                    "Spam, run scams or phishing, distribute malware, or manipulate engagement (fake accounts, automated likes or follows).",
                    "Impersonate any person or organisation, or misrepresent your affiliation.",
                    "Attempt to access accounts or data that aren't yours, probe or overload our systems, bypass rate limits or security measures, or scrape the service.",
                    "Break any applicable law.",
                ),
            ),
            LegalSection(
                "4. Moderation and enforcement",
                paragraphs = listOf(
                    "You can report posts, comments, messages and accounts. We review reports and may remove content, limit features, or warn, suspend or disable accounts that violate these Terms. Where possible we will tell you about action taken on your account through a notification. Repeated or severe violations may lead to permanent removal.",
                ),
            ),
            LegalSection(
                "5. Limits and availability",
                paragraphs = listOf(
                    "To keep the service fair and reliable we apply limits, for example on how many posts, messages, uploads, searches and reports can be made in a period of time, and on file sizes (images up to 15 MB, GIFs up to 10 MB, videos up to 50 MB, files up to 25 MB). The service is provided on an \"as is\" and \"as available\" basis and may be interrupted for maintenance or because of events outside our control.",
                ),
            ),
            LegalSection(
                "6. Disclaimers and liability",
                paragraphs = listOf(
                    "To the maximum extent permitted by law, Social Void disclaims all warranties, express or implied, including merchantability, fitness for a particular purpose and non-infringement. We are not responsible for content posted by users. To the extent permitted by law, our total liability for any claim relating to the service is limited to the amount you paid us to use it in the twelve months before the claim (which, for a free service, is zero). Nothing in these Terms limits liability that cannot be limited by law.",
                ),
            ),
            LegalSection(
                "7. Termination",
                paragraphs = listOf("You may stop using Social Void at any time. We may suspend or end your access if you violate these Terms or if we discontinue the service, in which case we will try to give you reasonable notice and a chance to download your data."),
            ),
            LegalSection(
                "8. Changes",
                paragraphs = listOf("We may update these Terms. If changes are significant we will notify you in the app before they take effect. Continuing to use Social Void after that means you accept the updated Terms."),
            ),
            LegalSection(
                "9. Contact",
                paragraphs = listOf("Questions about these Terms can be sent through the project's official GitHub repository."),
            ),
        ),
    )
}
