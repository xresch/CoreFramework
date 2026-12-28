package com.xresch.cfw.features.usermgmt;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map.Entry;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import com.google.common.base.Strings;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.xresch.cfw._main.CFW;
import com.xresch.cfw.datahandling.CFWForm;
import com.xresch.cfw.features.config.FeatureConfig;
import com.xresch.cfw.features.mail.CFWMailBuilder;
import com.xresch.cfw.features.mail.CFWMailProvider;
import com.xresch.cfw.features.spaces.FeatureSpaces.FeatureSpacesDefaults;
import com.xresch.cfw.logging.CFWLog;
import com.xresch.cfw.response.bootstrap.CFWHTMLItemFooter;
import com.xresch.cfw.response.bootstrap.CFWHTMLItemMenu;

/**************************************************************************************************************
 * 
 * @author Reto Scheiwiller, (c) Copyright 2019 
 * @license MIT-License
 **************************************************************************************************************/
public class CFWSessionData implements Serializable {
	
	/**
	 * 
	 */
	private static final long serialVersionUID = 2L;
	
	private static Logger logger = CFWLog.getLogger(CFWSessionData.class.getName());
	
	private boolean isLoggedIn = false;

	private String otp = null;
	private long otpCreatedMillis = 0;
	private long otpWrongAttemptCount = 0;
	private boolean otpNeedsVerification = false;
	
	private User user = null;
	private String clientIP = "";
	private String sessionID = null;
	private int spaceID = FeatureSpacesDefaults.DEFAULT.id();
	private boolean filterSpaceInclusive = true;
	private HashMap<Integer, Role> userRolesAndGroups = new HashMap<>();
	
	// Will contain key as:
	// For Roles: "{PermissionName}"
	// For Permissions: "{SpaceID}+{PermissionName}"
	private HashMap<String, Permission> userPermissionsSpaced = new HashMap<>();
	
	// Will contain key as:
	// For Both Permissions and Roles: "{PermissionName}"
	private HashMap<String, Permission> userPermissionsUnspaced = new HashMap<>();
	
	private HashMap<String, String> customProperties = new HashMap<>();
	
	//formID and form
	protected Cache<String, CFWForm> formCache;
	
	protected CFWHTMLItemMenu menu;
	protected CFWHTMLItemFooter footer;

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public CFWSessionData(String sessionID) {
		initializeFormCache();
		this.sessionID = sessionID;
		loadMenu(false);
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public void triggerLogin() {
		initializeFormCache();
		
		isLoggedIn = true;
		loadMenu(true);
		if(user != null) {
			user.lastLogin(new Timestamp(System.currentTimeMillis())).update();
		}
				
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public void triggerLogout() {
		
		isLoggedIn = false;
		
		// make new HashMaps instead of map.clear() to avoid some strange NullPointerExceptions that occurs for some strange reasons and I have absolutely no intention to now go and check why the hell this is happening, as it seems that it is caused by Jetty session handler, which stores a strange state into the database but I have no interest in finding out how to reproduce the issue, so I write this overly lengthy comment just to make sure you have something to laugh when you get to the end of this line. ;-P 
		userRolesAndGroups = new HashMap<>();
		userPermissionsSpaced = new HashMap<>();
		customProperties= new HashMap<>();
		
		CFW.DB.UserRoleMap.invalidateCache(this.user.id());
		formCache.invalidateAll();
		
		loadMenu(false);
		user = null;
		
		CFW.Context.App.getApp().removeSession(sessionID);
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public boolean isLoggedIn() {
		return isLoggedIn;
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public void isLoggedIn(boolean isLoggedIn) {
		 this.isLoggedIn = isLoggedIn;
	}
	

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public void setCustom(String key, String value) {
		this.customProperties.put(key, value);
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public String getCustom(String key) {
		return this.customProperties.get(key);
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public String removeCustom(String key) {
		 return this.customProperties.remove(key);
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public String getSessionID() {
		return sessionID;
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/	
	public User getUser() {
		return user;
	}
	

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public void setUser(User user) {
		if(user != null) {
			this.user = user;
			loadUserPermissions();
		}
	}
	
	/***********************************************************************
	 * 
	 ***********************************************************************/	
	public void setSpaceID(int spaceID) {
		this.spaceID = spaceID;
		
		loadMenu(isLoggedIn); // reload menu on space change
	}
	
	/***********************************************************************
	 * 
	 ***********************************************************************/	
	public int getSelectedSpaceID() {
		return spaceID;
	}
	
	/***********************************************************************
	 * 
	 ***********************************************************************/	
	public void setFilterSpaceInclusive(boolean filterSpaceInclusive) {
		this.filterSpaceInclusive = filterSpaceInclusive;
	}
	/***********************************************************************
	 * 
	 ***********************************************************************/	
	public boolean getFilterSpaceInclusive() {
		return filterSpaceInclusive;
	}
	
	/***********************************************************************
	 * Loads the current users roles and permissions
	 ***********************************************************************/
	public void loadUserPermissions() {
		if(user != null) {
			loadUserPermissions(user.id());
		}
	}
	
	/***********************************************************************
	 * Load the roles for the specified user. Also sets the userID
	 * of the user set in the session data. This is needed to check for permissions
	 * based on userID when API Token is used. 
	 * This is used to load permissions for API tokens.
	 ***********************************************************************/
	public void loadUserPermissions(int userID) {
		
		if(user != null) {
			user.id(userID);
		}
		
		//----------------------------------------------------
		// use putAll() to not clear the HashMaps which are 
		// cached in classes CFWDBUserRoleMap/CFWDBRolePermissionMap
		this.userRolesAndGroups = new HashMap<>();
		this.userRolesAndGroups.putAll( CFW.DB.Users.selectAllRolesAndGroupsForUser(userID) );
		this.userPermissionsSpaced = new HashMap<>();
		this.userPermissionsSpaced.putAll( CFW.DB.Users.selectPermissionsForUser(userID) );

		//----------------------------------------------------
		// Create Unspaced Permissions
		String separator = CFWDBRolePermissionMap.PERMISSION_SEPARATOR;
		this.userPermissionsUnspaced = new HashMap<>();
		for(Entry<String, Permission> entry : this.getUserPermissions().entrySet()) {
			String key = entry.getKey();
			Permission permission = entry.getValue();
			
			if( ! key.contains(separator) ) {
				userPermissionsUnspaced.put(key, permission);
			}else {
				String unspacedKey = key.split(separator)[1];
				userPermissionsUnspaced.put(unspacedKey, permission);
			}
		}
		
		//----------------------------------------------------
		// Reset Caches
		user.resetPermissions();
		CFW.DB.Spaces.resetCacheForUser(userID); // Needed to make sure Spaces are loaded correctly for admin users on first login
		
		//----------------------------------------------------
		// Reload the menu
		loadMenu(true);
	}
	
	/***********************************************************************
	 * 
	 ***********************************************************************/
	public void loadMenu(boolean withUserMenu) {
		menu = CFW.Registry.Components.createMenuInstance(this, withUserMenu);
		footer = CFW.Registry.Components.createDefaultFooterInstance();
	}
	
	/***********************************************************************
	 * 
	 ***********************************************************************/
	public void resetUser() {
		user = null;
	}
	
	/***********************************************************************
	 * 
	 ***********************************************************************/
	public HashMap<Integer, Role> getUserRolesAndGroups() {
		return userRolesAndGroups;
	}

	/***********************************************************************
	 * Will return a HashMap containing Permissions with spaced keys.
	 * 
	 * @return HashMap containing key as:
	 * <ul>
	 *   <li>For Roles: "{PermissionName}"</li>
	 *   <li>For Groups: "{SpaceID} + CFWDBRolePermissionMap.PERMISSION_SEPARATOR + {PermissionName}"</li>
	 * </ul>
	 ***********************************************************************/
	public HashMap<String, Permission> getUserPermissions() {
		return userPermissionsSpaced;
	}
	
	/***********************************************************************
	 * Check if OTP check is required for the current user after login is 
	 * attempted and session was generated
	 * 
	 * @return boolean
	 ***********************************************************************/
	public boolean otpIsRequired() {

		//-----------------------------------
		// Get OTP Config
		boolean isOTPEnabled = CFW.DB.Config.getConfigAsBoolean(
				FeatureUserManagement.CONFIG_CATEGORY_PW_POLICY_OTP
				, FeatureUserManagement.CONFIG_PWPOLICY_OTP_ENABLE
			);
		
		//-----------------------------------
		// Check do nothing
		CFWMailProvider mailProvider = CFW.Registry.Mail.getSelectedProvider();
		if(! isOTPEnabled
		|| (mailProvider == null || ! mailProvider.isMailingEnabled() )
		|| ( user == null || Strings.isNullOrEmpty(user.email()) ) 
		){
			return false;
		}

		return true;
	}
	
	/***********************************************************************
	 * Generates a new OTP and sends an OTP eMail for this session. Resets counters.
	 * 
	 * @return true if otpNotRequored or sending OTP was successful, false otherwise
	 ***********************************************************************/
	public boolean otpGenerateNew() {
		
		//-----------------------------------
		// Reset Login
		if( ! otpIsRequired() ) { return true; }
		
		//-----------------------------------
		// Get OTP Config
		int patternPercent = CFW.DB.Config.getConfigAsInt(
				FeatureUserManagement.CONFIG_CATEGORY_PW_POLICY_OTP
				, FeatureUserManagement.CONFIG_PWPOLICY_OTP_PATTERN_CHANCE
			);
		
		int validityMinutes = CFW.DB.Config.getConfigAsInt(
				FeatureUserManagement.CONFIG_CATEGORY_PW_POLICY_OTP
				, FeatureUserManagement.CONFIG_PWPOLICY_OTP_VALIDITY
			);
		
		otp = CFW.Random.patternedOTPMixed(patternPercent);
		otpCreatedMillis = System.currentTimeMillis();
		otpWrongAttemptCount = 0;
		otpNeedsVerification = true;
		
		//----------------------------------------
		// Create and Send Mail 
		
		String style =  "font-size: 36px;"
					  + " font-weight: bold;"
					  + " color: white;"
					  + " background-color: #081740;"
					  + " padding: 15px;"
					  ; 
		
		String mailContent = "<p><b>Following is your OTP, valid for <b>"+ validityMinutes +" minutes<b>. Never share this code with anyone:</b></p>"
				+ "<pre style=\""+style+"\"><code>" + otp +  "</code></pre>"
				+ "<p>" + CFW.Random.peculiarAutomatedMailEndings(0) + "</p>"
				+ "<p>The Automated Mailing System</p>"
				;
		
		HashMap<Integer, User> recipients = new HashMap<>();
		recipients.put(user.id(), user);
		
		CFWMailBuilder builder = new CFWMailBuilder("OTP - Never share with anyone: " + otp )
				.addMessage(mailContent, true)
				.fromNoReply()
				.recipientsTo(recipients)
				;
		
		//----------------------------------------
		// If there is an Error sending the eMail,
		// do not require OTP to be verified.
		// Else all logging might be blocked, including admins!
		boolean successful =  builder.send();
		if( ! successful) {
			otp = null;
			otpNeedsVerification = false;
		}
		
		return successful;

	}
	
	/***********************************************************************
	 * Check if OTP needs verification.
	 * 
	 * @return boolean true if OTP needs Verification, false otherwise
	 ***********************************************************************/
	public boolean otpNeedsVerification() {
		return otpNeedsVerification;
	}
		
	/***********************************************************************
	 * Check if OTP entered by user is correct.
	 * 
	 * @return boolean true if correct OTP or no verification needed, false otherwise 
	 ***********************************************************************/
	public boolean otpVerify(String usersOTP) {

		//---------------------------
		// Check needs Verification
		if( ! otpNeedsVerification || otp == null ) {
			return true;
		}
		
		//---------------------------
		// Check Validity
		int validityMinutes = CFW.DB.Config.getConfigAsInt(
				FeatureUserManagement.CONFIG_CATEGORY_PW_POLICY_OTP
				, FeatureUserManagement.CONFIG_PWPOLICY_OTP_VALIDITY
			);
		
		long millisPassed = System.currentTimeMillis() - otpCreatedMillis;
		long minutesPassed = Duration.ofMillis(millisPassed).toMinutes();
		
		if(minutesPassed > validityMinutes) {
			CFW.Messages.addWarningMessage("Your OTP reached the limit of it's validity period. A new one will be sent to your email.");
			otpGenerateNew();
			return false;
		}
		
		//---------------------------
		// Check Parameter
		if( Strings.isNullOrEmpty(usersOTP) ) {
			CFW.Messages.addInfoMessage("Your OTP was empty, please find your OTP in your email and provide it here.");
			return false;
		}
		
		//---------------------------
		// Verify OTP
		String trimmedOTP = usersOTP.trim();
		
		if( otp.equalsIgnoreCase(trimmedOTP) ) {
			
			otpNeedsVerification = false;
			otp = null;
			otpWrongAttemptCount = 0;
			return true;
		}
		
		//---------------------------
		// Handle Wrong Attempt
		otpWrongAttemptCount++;
		
		int allowedRetries = CFW.DB.Config.getConfigAsInt(
				FeatureUserManagement.CONFIG_CATEGORY_PW_POLICY_OTP
				, FeatureUserManagement.CONFIG_PWPOLICY_OTP_RETRIES
			);
		
		if(otpWrongAttemptCount >= allowedRetries) {
			CFW.Messages.addWarningMessage("You reached the number of allowed retries with the same OTP. A new one was sent to your email.");
			otpGenerateNew();
		}else {
			CFW.Messages.addWarningMessage("OTP didn't match. You have "+ (allowedRetries - otpWrongAttemptCount) +" attempts left with the current OTP.");
		}
		
		return false;
	}
	
	/***********************************************************************
	 * Will return a HashMap containing Permissions with unspaced keys.
	 * This is useful to check if a user has somewhere a permission in any 
	 * space, useful for example in the Manual.
	 * 
	 * @return HashMap containing key as:
	 * <ul>
	 *   <li>For Roles and Groups: "{SpaceID} + CFWDBRolePermissionMap.PERMISSION_SEPARATOR + {PermissionName}"</li>
	 * </ul>
	 ***********************************************************************/
	public HashMap<String, Permission> getUserPermissionsUnspaced() {
		return userPermissionsUnspaced;
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public CFWHTMLItemMenu getMenu() {
		if(menu == null) {
			loadMenu(isLoggedIn);
		}
		return menu;
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public CFWHTMLItemFooter getFooter() {
		return footer;
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public void addForm(CFWForm form){		
		formCache.put(form.getFormID(), form);	
	}
	

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public String getClientIP() {
		return clientIP;
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public void setClientIP(String clientIP) {
		this.clientIP = clientIP;
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	private void initializeFormCache() {
		if(formCache == null) {
			formCache = CacheBuilder.newBuilder()
				.initialCapacity(5)
				.maximumSize(20)
				.expireAfterAccess(CFW.DB.Config.getConfigAsInt(FeatureConfig.CATEGORY_TIMEOUTS, FeatureConfig.CONFIG_SESSIONTIMEOUT_USERS), TimeUnit.SECONDS)
				.build();
		}
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public void removeForm(CFWForm form){
		formCache.invalidate(form.getFormID());	
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public CFWForm getForm(String formID) {
		return formCache.getIfPresent(formID);
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/
	public Collection<CFWForm> getForms() {
		return formCache.asMap().values();
	}

	/***********************************************************************
	 * 
	 ***********************************************************************/	
	 private void writeObject(ObjectOutputStream oos) 
      throws IOException {
				
		//oos.defaultWriteObject();
		oos.writeObject(isLoggedIn);
		oos.writeObject(sessionID);
		oos.writeObject(clientIP);
		oos.writeObject(spaceID);
		oos.writeObject(filterSpaceInclusive);
		oos.writeObject(CFW.JSON.toJSON(customProperties));
		
		String username = null;
		if(user != null) {
			username = user.username();
			oos.writeObject(username);
		}else {
			oos.writeObject(null);
		}
		
		

		
		new CFWLog(logger).fine("Stored session state to DB: user="+username+", sessionID="+sessionID);
				 
    }

	/***********************************************************************
	 * 
	 ***********************************************************************/
    private void readObject(ObjectInputStream ois) throws ClassNotFoundException, IOException {
    	
    	//ois.defaultReadObject();
       
       this.isLoggedIn 			 = (boolean) ois.readObject();
       this.sessionID 			 = (String) ois.readObject();
       this.clientIP 			 = (String) ois.readObject();
       this.spaceID 			 = (int) ois.readObject();
       this.filterSpaceInclusive = (boolean) ois.readObject();
       this.customProperties 	 = CFW.JSON.fromJsonToLinkedHashMap((String)ois.readObject());
       
       String username		= (String) ois.readObject();
       if(isLoggedIn && username != null) {
    	   this.setUser(CFW.DB.Users.selectByUsernameOrMail(username));
    	   this.triggerLogin();
       }
       
       initializeFormCache();
       
       new CFWLog(logger).fine("Loaded session state from DB: user="+username+", sessionID="+sessionID);

    }
}
