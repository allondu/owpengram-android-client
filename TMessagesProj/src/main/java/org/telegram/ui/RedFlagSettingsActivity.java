package org.telegram.ui;

import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;

import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.RedFlagController;
import org.telegram.messenger.RedFlagNative;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalRecyclerView;

import java.util.ArrayList;

/**
 * OwpenGram: redFlag, the experimental receive path that does not need Google
 * Firebase Cloud Messaging. The entry point lives next to the Keep-Alive switch
 * in Notifications and Sounds, and is visible in every build (not debug-only).
 */
public class RedFlagSettingsActivity extends BaseFragment {

    private static final int BUTTON_ENABLED = 1;
    private static final int BUTTON_RUST = 2;
    private static final int BUTTON_NOTIFICATION = 3;

    private UniversalRecyclerView listView;

    @Override
    protected boolean useSimpleActionBar() {
        return true;
    }

    @Override
    public View createView(Context context) {
        setHasOwnBackground(true);
        simpleActionBar.setBackButtonImage(R.drawable.ic_ab_back);
        simpleActionBar.setTitle(getString(R.string.RedFlag));
        simpleActionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        FrameLayout contentView = new FrameLayout(context);
        listView = new UniversalRecyclerView(this, this::fillItems, this::onClick, null);
        listView.setSections();
        listView.setSectionsDrawBackground(true);
        listView.adapter.setApplyBackground(false);
        contentView.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        return fragmentView = contentView;
    }

    private void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asHeader(getString(R.string.RedFlag)));
        items.add(UItem.asShadow(getString(R.string.RedFlagInfo)));
        items.add(UItem.asCheck(BUTTON_ENABLED, getString(R.string.RedFlagWatching)).setChecked(RedFlagController.isEnabled()));
        items.add(UItem.asShadow(getString(R.string.RedFlagWatchingInfo)));
        items.add(UItem.asCheck(BUTTON_RUST, getString(R.string.RedFlagRust)).setChecked(RedFlagController.isRustEnabled()));
        items.add(UItem.asShadow(RedFlagNative.isAvailable()
                ? getString(R.string.RedFlagRustActive)
                : getString(R.string.RedFlagRustMissing)));
        items.add(UItem.asHeader(getString(R.string.RedFlagKeepAliveNotification)));
        items.add(UItem.asCheck(BUTTON_NOTIFICATION, getString(R.string.RedFlagKeepAliveNotification))
                .setChecked(ApplicationLoader.isKeepAliveNotificationEnabled()));
        items.add(UItem.asShadow(getString(R.string.RedFlagKeepAliveNotificationInfo)));
    }

    private void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id == BUTTON_ENABLED) {
            RedFlagController.setEnabled(!RedFlagController.isEnabled());
            listView.adapter.update(true);
        } else if (item.id == BUTTON_RUST) {
            RedFlagController.setRustEnabled(!RedFlagController.isRustEnabled());
            listView.adapter.update(true);
        } else if (item.id == BUTTON_NOTIFICATION) {
            boolean enabled = !ApplicationLoader.isKeepAliveNotificationEnabled();
            MessagesController.getGlobalNotificationsSettings().edit()
                    .putBoolean("keepAliveNotification", enabled).apply();
            ApplicationLoader.startPushService();
            listView.adapter.update(true);
        }
    }

    @Override
    public boolean isSupportEdgeToEdge() {
        return true;
    }

    @Nullable
    @Override
    protected RecyclerListView getListViewForSimpleGlass() {
        return listView;
    }
}
