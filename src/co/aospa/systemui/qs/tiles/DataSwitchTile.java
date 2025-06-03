package co.aospa.systemui.qs.tiles;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.quicksettings.Tile;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.widget.Toast;

import androidx.annotation.Nullable;

import com.android.internal.logging.MetricsLogger;
import com.android.internal.telephony.TelephonyIntents;
import com.android.systemui.SysUIToast;
import com.android.systemui.animation.Expandable;
import com.android.systemui.dagger.qualifiers.Background;
import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.plugins.ActivityStarter;
import com.android.systemui.plugins.FalsingManager;
import com.android.systemui.plugins.qs.QSTile.BooleanState;
import com.android.systemui.plugins.statusbar.StatusBarStateController;
import com.android.systemui.qs.QSHost;
import com.android.systemui.qs.QsEventLogger;
import com.android.systemui.qs.logging.QSLogger;
import com.android.systemui.qs.tileimpl.QSTileImpl;
import com.android.systemui.R;

import java.util.ArrayList;
import java.util.List;

import javax.inject.Inject;

public class DataSwitchTile extends QSTileImpl<BooleanState> {
    public static final String TILE_SPEC = "dataswitch";
    private static final String SETTING_USER_PREF_DATA_SUB = "user_preferred_data_sub";
    private final SubscriptionManager mSubscriptionManager;
    private final TelephonyManager mTelephonyManager;

    private final BroadcastReceiver mStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshState();
        }
    };

    private boolean mRegistered;

    @Inject
    public DataSwitchTile(
            QSHost host,
            QsEventLogger uiEventLogger,
            @Background Looper backgroundLooper,
            @Main Handler mainHandler,
            FalsingManager falsingManager,
            MetricsLogger metricsLogger,
            StatusBarStateController statusBarStateController,
            ActivityStarter activityStarter,
            QSLogger qsLogger
    ) {
        super(host, uiEventLogger, backgroundLooper, mainHandler, falsingManager, metricsLogger,
                statusBarStateController, activityStarter, qsLogger);
        mSubscriptionManager = SubscriptionManager.from(host.getContext());
        mTelephonyManager = TelephonyManager.from(host.getContext());
    }

    @Override
    public boolean isAvailable() {
        int count = TelephonyManager.getDefault().getPhoneCount();
        Log.d(TAG, "phoneCount: " + count);
        return count >= 2;
    }

    @Override
    public BooleanState newTileState() {
        return new BooleanState();
    }

    @Override
    public void handleSetListening(boolean listening) {
        if (listening && !mRegistered) {
            IntentFilter filter = new IntentFilter(TelephonyIntents.ACTION_SIM_STATE_CHANGED);
            filter.addAction(TelephonyIntents.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED);
            filter.addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
            mContext.registerReceiver(mStateReceiver, filter, null, mHandler);
            mRegistered = true;
            refreshState();
        } else if (!listening && mRegistered) {
            mContext.unregisterReceiver(mStateReceiver);
            mRegistered = false;
        }
    }

    private List<SubscriptionInfo> getDataSubscriptions() {
        List<SubscriptionInfo> subscriptions = mSubscriptionManager.getActiveSubscriptionInfoList(
                true);
        List<SubscriptionInfo> selectable = new ArrayList<>();
        if (subscriptions != null) {
            for (SubscriptionInfo subscription : subscriptions) {
                if (!subscription.isOpportunistic()) {
                    selectable.add(subscription);
                }
            }
        }
        return selectable;
    }

    @Override
    public void handleClick(@Nullable Expandable expandable) {
        if (mTelephonyManager.getCallState() != TelephonyManager.CALL_STATE_IDLE) {
            return;
        }

        List<SubscriptionInfo> subscriptions = getDataSubscriptions();
        if (subscriptions.size() < 2) {
            int message = subscriptions.isEmpty() ? R.string.qs_data_switch_toast_0
                    : R.string.qs_data_switch_toast_1;
            SysUIToast.makeText(mContext, mContext.getString(message), Toast.LENGTH_LONG).show();
            return;
        }

        try {
            switchDataSubscription(subscriptions);
        } catch (RuntimeException e) {
            Log.w(TAG, "Couldn't switch the default data SIM", e);
        } finally {
            refreshState();
        }
    }

    @Override
    public Intent getLongClickIntent() {
        return new Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS);
    }

    @Override
    public CharSequence getTileLabel() {
        return mContext.getString(R.string.qs_data_switch_label);
    }

    @Override
    protected void handleUpdateState(BooleanState state, Object arg) {
        int defaultPhoneId = SubscriptionManager.getPhoneId(
                SubscriptionManager.getDefaultDataSubscriptionId());
        boolean isFirstSim = defaultPhoneId <= 0;
        state.icon = ResourceIcon.get(isFirstSim ? R.drawable.ic_qs_data_switch_1
                : R.drawable.ic_qs_data_switch_2);
        state.label = getTileLabel();
        state.secondaryLabel = mContext.getString(isFirstSim ? R.string.qs_data_switch_text_1
                : R.string.qs_data_switch_text_2);
        state.contentDescription = mContext.getString(
                isFirstSim ? R.string.qs_data_switch_changed_1 : R.string.qs_data_switch_changed_2);
        state.value = getDataSubscriptions().size() >= 2
                && mTelephonyManager.getCallState() == TelephonyManager.CALL_STATE_IDLE;
        state.state = state.value ? Tile.STATE_ACTIVE : Tile.STATE_UNAVAILABLE;
    }

    private void switchDataSubscription(List<SubscriptionInfo> subscriptions) {
        int currentSubId = SubscriptionManager.getDefaultDataSubscriptionId();
        int currentIndex = 0;
        while (currentIndex < subscriptions.size()
                && subscriptions.get(currentIndex).getSubscriptionId() != currentSubId) {
            currentIndex++;
        }

        boolean hasCurrentSubscription = currentIndex < subscriptions.size();
        int nextIndex = hasCurrentSubscription ? (currentIndex + 1) % subscriptions.size() : 0;
        int nextSubId = subscriptions.get(nextIndex).getSubscriptionId();
        TelephonyManager next = mTelephonyManager.createForSubscriptionId(nextSubId);
        int reason = TelephonyManager.DATA_ENABLED_REASON_USER;
        boolean dataEnabled = hasCurrentSubscription
                && mTelephonyManager.createForSubscriptionId(currentSubId)
                        .isDataEnabledForReason(reason);
        boolean wasEnabled = hasCurrentSubscription && next.isDataEnabledForReason(reason);
        if (!canSwitchDataSubscription(currentSubId, nextSubId, hasCurrentSubscription)) {
            return;
        }

        boolean updateData = dataEnabled != wasEnabled;
        boolean confirmed = false;
        try {
            if (updateData) {
                // Carry the user preference over before making the new SIM the default.
                next.setDataEnabledForReason(reason, dataEnabled);
                if (!canSwitchDataSubscription(currentSubId, nextSubId, hasCurrentSubscription)) {
                    return;
                }
            }
            mSubscriptionManager.setDefaultDataSubId(nextSubId);
            confirmed = SubscriptionManager.getDefaultDataSubscriptionId() == nextSubId;
            if (confirmed) {
                Settings.Global.putInt(mContext.getContentResolver(), SETTING_USER_PREF_DATA_SUB,
                        nextSubId);
            } else {
                Log.w(TAG, "Default data SIM change was not confirmed");
            }
        } finally {
            if (updateData && !confirmed) {
                restoreDataPreference(next, nextSubId, wasEnabled);
            }
        }
    }

    private boolean canSwitchDataSubscription(int currentSubId, int nextSubId,
            boolean hadCurrentSubscription) {
        return (!hadCurrentSubscription || mSubscriptionManager.isActiveSubscriptionId(currentSubId))
                && mSubscriptionManager.isActiveSubscriptionId(nextSubId)
                && SubscriptionManager.getDefaultDataSubscriptionId() == currentSubId
                && mTelephonyManager.getCallState() == TelephonyManager.CALL_STATE_IDLE;
    }

    private void restoreDataPreference(TelephonyManager next, int nextSubId, boolean wasEnabled) {
        try {
            int observedSubId = SubscriptionManager.getDefaultDataSubscriptionId();
            // An invalid read can mean the service is unavailable. Avoid changing a SIM
            // that may already be the default.
            if (SubscriptionManager.isValidSubscriptionId(observedSubId)
                    && observedSubId != nextSubId
                    && mSubscriptionManager.isActiveSubscriptionId(nextSubId)) {
                next.setDataEnabledForReason(TelephonyManager.DATA_ENABLED_REASON_USER, wasEnabled);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Couldn't restore the destination SIM's data preference", e);
        }
    }
}
