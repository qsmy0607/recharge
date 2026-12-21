package cn.lkx.kami.web;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;

class ChannelNotesTest {
    @Test void listsMissingChannelsAndPersistsFirstAndLaterEdits(){
        var db=new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:notes;MODE=MySQL;DB_CLOSE_DELAY=-1","sa",""));
        db.execute("CREATE TABLE admin_channel_notes(provider VARCHAR(32) PRIMARY KEY,note VARCHAR(200),updated_at TIMESTAMP)");
        db.update("INSERT INTO admin_channel_notes(provider,note) VALUES('charles','existing')");
        var before=ConsoleController.channelNotes(db);
        assertTrue(before.contains(new ConsoleController.ChannelNote("easysub","")));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM admin_channel_notes",Integer.class));
        ConsoleController.saveChannelNote(db,"easysub","first");
        assertTrue(ConsoleController.channelNotes(db).contains(new ConsoleController.ChannelNote("easysub","first")));
        ConsoleController.saveChannelNote(db,"easysub","second");
        var after=ConsoleController.channelNotes(db);
        assertTrue(after.contains(new ConsoleController.ChannelNote("easysub","second")));
        assertTrue(after.contains(new ConsoleController.ChannelNote("charles","existing")));
        assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM admin_channel_notes",Integer.class));
    }
}
