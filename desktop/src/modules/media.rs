//! media.*: the Photos library (peer of MediaModule.kt). It has no music, so `audio` finds nothing.
// The helpers below are used by the macOS and Linux code only; elsewhere this module is the unsupported stub.
#![cfg_attr(not(any(target_os = "macos", target_os = "linux")), allow(dead_code))]
use super::{int, invalid, text, Call};
use crate::types::{BridgeError, Outcome};

const MAX_READ: usize = 7 * 1024 * 1024;

#[cfg(not(target_os = "linux"))]
use mac as platform;
#[cfg(target_os = "linux")]
use linux as platform;
#[cfg(target_os = "linux")]
mod linux;

pub fn invoke(call: &Call) -> Outcome {
    let kind = text(call.args, "kind")?;
    if !["images", "video", "audio"].contains(&kind) {
        return Err(invalid("kind must be images, video or audio"));
    }
    match call.method {
        "media.query" => {
            let limit = int(call.args, "limit")?.unwrap_or(100);
            let offset = int(call.args, "offset")?.unwrap_or(0);
            if !(1..=500).contains(&limit) || offset < 0 {
                return Err(invalid("limit is 1 to 500 and offset 0 or more"));
            }
            if kind == "audio" {
                return Ok(serde_json::json!([]));
            }
            platform::query(kind, int(call.args, "since")?, limit as usize, offset as usize)
        }
        "media.thumbnail" => {
            let size = int(call.args, "size")?.unwrap_or(256);
            if !(64..=512).contains(&size) {
                return Err(invalid("size must be 64 to 512"));
            }
            platform::thumbnail(text(call.args, "id")?, size as f64)
        }
        "media.read" => platform::read(text(call.args, "id")?),
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

pub fn ask_system() -> Result<(), BridgeError> {
    platform::allowed()
}

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use crate::modules::{files::mime_of, wire};
    use block2::RcBlock;
    use objc2::{rc::Retained, runtime::AnyObject};
    use objc2_app_kit::{NSBitmapImageFileType, NSBitmapImageRep, NSImage};
    use objc2_core_foundation::CGSize;
    use objc2_foundation::{
        ns_string, NSArray, NSBundle, NSData, NSDate, NSDictionary, NSError, NSNumber, NSObjectNSKeyValueCoding,
        NSSortDescriptor, NSString,
    };
    use objc2_photos::*;
    use serde_json::json;
    use std::{path::Path, ptr::NonNull, sync::{mpsc, Arc, Mutex}, time::Duration};

    pub fn allowed() -> Result<(), BridgeError> {
        let ok = |s| s == PHAuthorizationStatus::Authorized || s == PHAuthorizationStatus::Limited;
        if ok(unsafe { PHPhotoLibrary::authorizationStatusForAccessLevel(PHAccessLevel::ReadWrite) }) {
            return Ok(());
        }
        // macOS stops a process that asks without saying why in its Info.plist.
        if NSBundle::mainBundle().bundleIdentifier().is_none() {
            return Err(BridgeError::new("unavailable", "Photos need the Barebone app bundle"));
        }
        let (tx, rx) = mpsc::channel();
        let done = RcBlock::new(move |status: PHAuthorizationStatus| {
            let _ = tx.send(status);
        });
        unsafe { PHPhotoLibrary::requestAuthorizationForAccessLevel_handler(PHAccessLevel::ReadWrite, &done) };
        match rx.recv_timeout(Duration::from_secs(120)) {
            Ok(status) if ok(status) => Ok(()),
            _ => Err(BridgeError::new(
                "os_permission_missing",
                "Allow this app in System Settings, Privacy & Security, Photos",
            )),
        }
    }

    /// The original file of a photo or video.
    fn original(asset: &PHAsset) -> Option<Retained<PHAssetResource>> {
        let all = unsafe { PHAssetResource::assetResourcesForAsset(asset) };
        all.iter()
            .find(|r| matches!(unsafe { r.r#type() }, PHAssetResourceType::Photo | PHAssetResourceType::Video))
            .or_else(|| all.firstObject())
    }

    fn size_of(resource: &PHAssetResource) -> u64 {
        // PHAssetResource has no public size; this key has been there since macOS 10.15.
        let size = resource.valueForKey(ns_string!("fileSize"));
        size.and_then(|s| s.downcast::<NSNumber>().ok()).map_or(0, |n| n.as_u64())
    }

    pub fn query(kind: &str, since: Option<i64>, limit: usize, offset: usize) -> Outcome {
        allowed()?;
        let of = if kind == "video" { PHAssetMediaType::Video } else { PHAssetMediaType::Image };
        let found = unsafe {
            let options = PHFetchOptions::new();
            let newest = NSSortDescriptor::sortDescriptorWithKey_ascending(Some(ns_string!("creationDate")), false);
            options.setSortDescriptors(Some(&NSArray::from_retained_slice(&[newest])));
            PHAsset::fetchAssetsWithMediaType_options(of, Some(&options))
        };
        let ms = |d: Option<Retained<NSDate>>| d.map(|d| (d.timeIntervalSince1970() * 1000.0) as i64);
        let mut rows = Vec::new();
        for i in offset..unsafe { found.count() } {
            let asset = unsafe { found.objectAtIndex(i) };
            let taken = ms(unsafe { asset.creationDate() });
            // Newest first, so nothing after this one is newer.
            if rows.len() == limit || since.is_some_and(|since| taken.unwrap_or(0) < since) {
                break;
            }
            let file = original(&asset);
            let name = file.as_ref().map(|f| unsafe { f.originalFilename() }.to_string()).unwrap_or_default();
            let mut row = unsafe {
                json!({
                    "id": asset.localIdentifier().to_string(),
                    "name": name,
                    "mime": mime_of(Path::new(&name)),
                    "size": file.map_or(0, |f| size_of(&f)),
                    "width": asset.pixelWidth(),
                    "height": asset.pixelHeight(),
                })
            };
            if kind == "video" {
                row["durationMs"] = json!((unsafe { asset.duration() } * 1000.0) as i64);
            }
            if let Some(taken) = taken {
                row["dateTaken"] = json!(taken);
            }
            rows.push(row);
        }
        Ok(json!(rows))
    }

    fn find(id: &str) -> Result<Retained<PHAsset>, BridgeError> {
        allowed()?;
        let ids = NSArray::from_retained_slice(&[NSString::from_str(id)]);
        unsafe { PHAsset::fetchAssetsWithLocalIdentifiers_options(&ids, None).firstObject() }
            .ok_or_else(|| invalid("No item with that id"))
    }

    pub fn thumbnail(id: &str, size: f64) -> Outcome {
        let asset = find(id)?;
        let out: Arc<Mutex<Option<Vec<u8>>>> = Arc::default();
        let result = out.clone();
        let done = RcBlock::new(move |image: *mut NSImage, _: *mut NSDictionary| {
            if let Some(image) = unsafe { image.as_ref() } {
                *result.lock().unwrap_or_else(|e| e.into_inner()) = jpeg(image);
            }
        });
        unsafe {
            let options = PHImageRequestOptions::new();
            options.setSynchronous(true);
            options.setNetworkAccessAllowed(true);
            options.setResizeMode(PHImageRequestOptionsResizeMode::Exact);
            PHImageManager::defaultManager().requestImageForAsset_targetSize_contentMode_options_resultHandler(
                &asset,
                CGSize { width: size, height: size },
                PHImageContentMode::AspectFill,
                Some(&options),
                &done,
            );
        }
        let data = out.lock().unwrap_or_else(|e| e.into_inner()).take();
        data.map(|d| json!({ "data": wire(&d) })).ok_or_else(|| BridgeError::new("failed", "No thumbnail for that item"))
    }

    fn jpeg(image: &NSImage) -> Option<Vec<u8>> {
        let bitmap = NSBitmapImageRep::imageRepWithData(&*image.TIFFRepresentation()?)?;
        let none = NSDictionary::<NSString, AnyObject>::new();
        unsafe { bitmap.representationUsingType_properties(NSBitmapImageFileType::JPEG, &none) }.map(|d| d.to_vec())
    }

    pub fn read(id: &str) -> Outcome {
        let file = original(&*find(id)?).ok_or_else(|| invalid("could not read the item"))?;
        let big = || invalid("too large; use files.* for big files");
        if size_of(&file) > MAX_READ as u64 {
            return Err(big());
        }
        let data: Arc<Mutex<Vec<u8>>> = Arc::default();
        let part = data.clone();
        let received = RcBlock::new(move |chunk: NonNull<NSData>| {
            let mut data = part.lock().unwrap_or_else(|e| e.into_inner());
            // One byte over is enough to know, whatever the size said.
            if data.len() <= MAX_READ {
                data.extend_from_slice(&unsafe { chunk.as_ref() }.to_vec());
            }
        });
        let (tx, rx) = mpsc::channel();
        let done = RcBlock::new(move |error: *mut NSError| {
            let _ = tx.send(error.is_null());
        });
        unsafe {
            let options = PHAssetResourceRequestOptions::new();
            // The original may only be in iCloud.
            options.setNetworkAccessAllowed(true);
            PHAssetResourceManager::defaultManager()
                .requestDataForAssetResource_options_dataReceivedHandler_completionHandler(&file, Some(&options), &received, &done);
        }
        if rx.recv_timeout(Duration::from_secs(120)) != Ok(true) {
            return Err(invalid("could not read the item"));
        }
        let data = std::mem::take(&mut *data.lock().unwrap_or_else(|e| e.into_inner()));
        if data.len() > MAX_READ {
            return Err(big());
        }
        let name = unsafe { file.originalFilename() }.to_string();
        Ok(json!({ "data": wire(&data), "mime": mime_of(Path::new(&name)) }))
    }
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
mod mac {
    use super::*;

    const NO: &str = "Photos are not available on this platform yet";
    pub fn allowed() -> Result<(), BridgeError> { Ok(()) }
    pub fn query(_: &str, _: Option<i64>, _: usize, _: usize) -> Outcome { Err(BridgeError::new("unsupported", NO)) }
    pub fn thumbnail(_: &str, _: f64) -> Outcome { Err(BridgeError::new("unsupported", NO)) }
    pub fn read(_: &str) -> Outcome { Err(BridgeError::new("unsupported", NO)) }
}
