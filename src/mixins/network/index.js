// Whether the server is out of reach, for whatever reason: App.vue keeps asking it.
module.exports = {
    computed: {
        offline() {
            return this.$store.state.offline;
        },
    },
};
