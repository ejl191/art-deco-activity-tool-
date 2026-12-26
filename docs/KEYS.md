# Adding your own keys

Deco Outings works without any key. Two optional ones add more:

| Key | What it adds | Cost |
| --- | --- | --- |
| [Google Places](#google-places) | Ratings, prices, and opening hours for nearly every business | Free for up to 1,000 searches a month. Needs a payment card |
| [Ticketmaster](#ticketmaster) | Concerts, sports, theater and other ticketed events within your dates | Free. No card |

A key is like a password. Put it only in the app, never in a chat, email or public page.

## Google Places

Allow about 15 minutes. A computer is easier than a phone, but you will copy two values from the app, so have your phone nearby.

Google renames buttons now and then. If a name below does not match, look for the nearest equivalent.

### 1. Create a project

1. Open [console.cloud.google.com](https://console.cloud.google.com/) and sign in with your Google account.
2. Accept the terms if asked.
3. Open the project menu at the top of the page, next to the Google Cloud logo, and choose **New project**.
4. Name it `Deco Outings`. Leave the organization as it is. Choose **Create**.
5. When it is ready, open the project menu again and select **Deco Outings**. Its name should now show at the top. Every step below happens inside this project.

### 2. Add billing

Google wants a card on file even if you only use the free amount.

1. Open the menu at the top left and choose **Billing**.
2. Choose **Link a billing account**, then **Create billing account**. If you already have one, select it.
3. Enter your country, address and card.

If you are new to Google Cloud you are usually offered a free trial. Google does not charge the card during the trial, and afterwards only if you choose to upgrade to a full account. If you do not upgrade, the key stops working when the trial ends.

### 3. Turn on the Places API

1. Open the menu and choose **APIs & Services**, then **Library**.
2. Search for `Places API (New)`.
3. Open the result named exactly **Places API (New)**. There is also an older one named only "Places API", which will not work.
4. Choose **Enable**.

If Google offers to create an API key at this point, you can accept it. Then edit that key in the next step instead of creating another.

### 4. Create a key that only this app can use

1. On your phone, open Deco Outings and go to **Settings**, then **Google and Ticketmaster**. Leave this screen open. It shows a package name and a SHA-1 fingerprint, each with a **Copy** button.
2. On the computer, open **APIs & Services**, then **Credentials**.
3. Choose **Create credentials**, then **API key**.
4. Name it `Deco Outings phone`.
5. Under **API restrictions**, choose **Restrict key** and tick only **Places API (New)**.
6. Under **Application restrictions**, choose **Android apps**, then **Add**, and enter:
   - Package name: `com.ejl191.outings`
   - SHA-1 fingerprint: the one shown in the app. For the released app it is
     `1E:00:4A:3B:29:25:EB:D9:30:4D:13:86:6A:71:D1:59:91:A8:40:39`
7. Choose **Create** or **Save**.
8. Copy the key. It begins with `AIza`. To see it again later, open **Credentials** and choose **Show key**.

These two restrictions mean that someone who finds your key cannot simply use it elsewhere.

### 5. Set a daily limit

The app counts its own searches and stops at 900 a month. This step makes Google enforce a limit too, so a mistake cannot cost you money.

1. Open **APIs & Services**, then **Enabled APIs & services**, then **Places API (New)**, then the **Quotas** tab.
2. Filter the list for `SearchNearby` and find the row that counts requests **per day**.
3. Tick it, choose **Edit**, set it to `30`, and submit. Thirty a day is at most 930 a month, which is inside the free 1,000. It allows five new areas a day.
4. Do the same for `GetPlace`, set to `150`. The app uses this only to recognize places in your Google Maps history.

It is also worth setting an alert. Open **Billing**, then **Budgets & alerts**, create a budget of $1, and leave the email alerts on. An alert only tells you. It does not stop anything.

### 6. Put the key in the app

1. Get the key onto your phone in a way you trust, such as a password manager, or open the **Credentials** page in your phone's browser and copy it there.
2. In Deco Outings, open **Settings**, then **Google and Ticketmaster**, paste it into **Google key** and choose **Save**.
3. Go to **Discover**. Restaurants, museums and shops should start to show "Rated 4.6 by 1,200 on Google Maps".

A new key or a changed restriction can take about five minutes to start working.

### If it does not work

The app shows Google's own message below the suggestion card and on the keys screen.

| Message mentions | What to do |
| --- | --- |
| "has not been used in project" or "disabled" | Step 3 was missed, or was done in another project. Turn on **Places API (New)** and wait five minutes |
| "billing" | Step 2 is not finished. Check that the billing account is linked to this project |
| "API key not valid" | Part of the key is missing. Remove it in the app and paste it again |
| "Android client application" or "blocked" | The package name or fingerprint does not match. Copy both from the app again. If it still fails, set **Application restrictions** to **None**, and keep the API restriction and the daily limits |
| "has reached a limit set for your key" | The daily limit from step 5 was reached. It starts again at midnight, Pacific time |
| "this month's free searches are used up" | The app reached its own limit of 900. It carries on with the free sources and starts again on the 1st, Pacific time |

### What it costs

Ratings and hours are in Google's Enterprise tier. That includes 1,000 Nearby Search requests a month, then costs $35 per 1,000. Looking at a new area, or at another distance, uses 6. Distances over 30 miles all share one answer, because Google looks no farther than that. Google can change this, so check the [current price list](https://developers.google.com/maps/billing-and-pricing/pricing).

Google does not allow apps to store its ratings and hours. The app asks again each time it is reopened, which uses another 6.

## Ticketmaster

Allow about 5 minutes.

1. Open [developer-acct.ticketmaster.com](https://developer-acct.ticketmaster.com/user/register) and register. If that page has moved, open [developer.ticketmaster.com](https://developer.ticketmaster.com/) and look for **Get your API key**.
2. Fill in your name and email. For company and website you can put "Personal use" and any page of your own.
3. Confirm your email address and sign in.
4. Choose your name at the top right, then **My Apps**. An app has already been made for you.
5. Open it and copy the **Consumer Key**. That is your key. You do not need the Consumer Secret.
6. In Deco Outings, open **Settings**, then **Google and Ticketmaster**, paste it into **Ticketmaster key** and choose **Save**.

An **Events** choice then appears on Discover. The free key allows 5,000 requests a day. The app uses a few each time you open an area.

Ticketmaster covers the United States and Canada best, along with parts of Europe, Australia, New Zealand and Mexico.

## Removing a key

In the app, open **Settings**, then **Google and Ticketmaster**, and choose **Remove**. To cancel a key altogether, delete it on the Google or Ticketmaster page where you made it. Do that if you think someone else has seen it.
