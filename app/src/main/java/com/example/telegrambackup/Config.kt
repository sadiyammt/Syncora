package com.example.telegrambackup

/**
 * আপনার নিজের Bot Token ও Chat ID এখানে বসিয়ে রাখুন, তাহলে অ্যাপ প্রথমবার
 * ইনস্টল হয়ে ওপেন করার সাথে সাথেই এগুলো অটো-ফিল হয়ে থাকবে।
 *
 * খালি ("") রাখলে অ্যাপে আগের মতোই ম্যানুয়ালি বসাতে হবে।
 *
 * সতর্কতা: এখানে বসালে এই টোকেন কোডের সাথেই থাকবে। রিপো GitHub-এ Private
 * রাখবেন এবং কখনো এই ফাইলটা অন্য কারো সাথে শেয়ার করবেন না।
 */
object Config {
    // উদাহরণ: "123456789:ABCdefGhIJKlmNoPQRsTUVwxyZ"
    const val DEFAULT_BOT_TOKEN = ""

    // উদাহরণ: "987654321"
    const val DEFAULT_CHAT_ID = ""
}
