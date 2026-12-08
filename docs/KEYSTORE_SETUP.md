# First-Time Keystore Setup Guide (OpencodeX)

This guide walks you through creating **one permanent Release signing key** and adding it to GitHub Secrets so every Release APK of **OpencodeX** is always signed with the **exact same key** (never random keys).

> **Why is using the same key so important?**
> Android refuses to install an app update over an older version if the signing key changes. Google Play also requires the same upload key for every update. Creating this key once and backing it up guarantees smooth updates forever.

---

## Debug APK Signing (Already Ready!)

You do **not** need to set up anything for **Debug APKs**.
- The project includes a consistent debug keystore (`debug.keystore.base64`).
- Both AI Studio and GitHub Actions decode this exact same key for every Debug build.

---

## Release APK Signing (One-Time Setup)

### Step 1: Generate Your Permanent Keystore (`my-upload-key.jks`)

Open a terminal on your computer (with Java / JDK installed) and run the command below.
> **Important:** Keep `-alias upload` exactly as written — `app/build.gradle.kts` expects the alias `upload`.

```bash
keytool -genkeypair -v \
  -keystore my-upload-key.jks \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -alias upload
```

When prompted:
1. **Enter keystore password:** Choose a strong password (remember this — this is your `STORE_PASSWORD`).
2. **Re-enter new password:** Type the same password again.
3. **First and last name:** `Tamal Mitra`
4. **Organizational unit / Organization / City / State / Country code:** Fill in your details (e.g., `OpencodeX`, `IN`, etc.).
5. Confirm with `yes`.
6. **Enter key password for `<upload>`:** Press **Enter** to use the same password as the keystore (recommended) or enter a separate password (remember this — this is your `KEY_PASSWORD`).

> **STOP AND BACK UP `my-upload-key.jks` RIGHT NOW!**
> Save a copy of `my-upload-key.jks` and both passwords in a safe private place (password manager / encrypted USB / private Google Drive). **Never commit `my-upload-key.jks` to GitHub.**

---

### Step 2: Convert `my-upload-key.jks` to Base64

GitHub Secrets only accept text, so convert the keystore file into a single Base64 text string:

- **macOS:**
  ```bash
  base64 -i my-upload-key.jks | tr -d '\n' | pbcopy
  ```
  *(This copies the Base64 string directly to your clipboard.)*

- **Linux:**
  ```bash
  base64 -w 0 my-upload-key.jks > keystore_base64.txt
  ```
  *(Open `keystore_base64.txt`, copy all text, then delete `keystore_base64.txt`.)*

- **Windows (PowerShell):**
  ```powershell
  [Convert]::ToBase64String([IO.File]::ReadAllBytes("my-upload-key.jks")) | Set-Clipboard
  ```
  *(This copies the Base64 string directly to your clipboard.)*

---

### Step 3: Add the 3 Secrets in GitHub

1. Open your repository on GitHub: **https://github.com/Imanagnator/OpencodeX**
2. Click **Settings** (top navigation bar).
3. In the left sidebar, click **Secrets and variables** → **Actions**.
4. Click **New repository secret** and add these **exact 3 secrets**:

| Secret Name | Value |
| :--- | :--- |
| `RELEASE_KEYSTORE_BASE64` | The single-line Base64 text from Step 2 |
| `STORE_PASSWORD` | Your keystore password from Step 1 |
| `KEY_PASSWORD` | Your key password for alias `upload` from Step 1 (same as `STORE_PASSWORD` if you pressed Enter) |

---

### Step 4: Trigger Your First Signed Release Build

1. Go to the **Actions** tab in your repository.
2. Select **Android CI** on the left.
3. Click **Run workflow** → **Run workflow**.
4. When it finishes (green checkmark), scroll down to **Artifacts** and download both:
   - `OpencodeX-v<version>-debug-apk`
   - `OpencodeX-v<version>-release-apk`

Every future push and tagged release will now automatically build **both** Debug and signed Release APKs using your exact same persistent keys!
